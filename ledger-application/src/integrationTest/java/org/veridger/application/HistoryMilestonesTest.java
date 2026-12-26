// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleRetractionService;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.Counter;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.LockWaits;

/**
 * The milestones of a history row are the ones that its records were linked to when it was written, by the names of that time; the
 * links and names of later writes change nothing in it.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class HistoryMilestonesTest {

    private static final String ONE = "1.0";
    private static final String TWO = "2.0";

    /** Two milestones in the project, and the author may link and rename them. */
    private static void twoMilestones(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "milestone_update");
        s.ensureMilestone(ONE);
        s.ensureMilestone(TWO);
    }

    private static List<String> milestonesOf(Scenario s, long historyId) {
        List<String> names = new ArrayList<>();
        s.ctx().jdbc().sql("SELECT milestone_name FROM history_milestone hm JOIN history h ON h.id = hm.history_id "
                + "AND h.project_id = hm.project_id AND h.occurred_at = hm.occurred_at WHERE hm.history_id = :id ORDER BY milestone_name")
                .param("id", historyId).query(rs -> {
                    names.add(rs.getString(1));
                });
        return names;
    }

    /** The milestones of the rows of one entity after the row {@code after}, oldest first. */
    private static List<List<String>> rowsOf(Scenario s, String entityId, long after) {
        List<List<String>> milestones = new ArrayList<>();
        for (Long id : s.ctx().jdbc().sql("SELECT id FROM history WHERE entity_id = :id AND id > :after ORDER BY id")
                .param("id", entityId).param("after", after).query(Long.class).list()) {
            milestones.add(milestonesOf(s, Objects.requireNonNull(id)));
        }
        return milestones;
    }

    private static long lastId(Scenario s) {
        return s.ctx().jdbc().sql("SELECT MAX(id) FROM history").query(Long.class).single();
    }

    private static String milestoneId(Scenario s, String name) {
        return s.ctx().jdbc().sql("SELECT id FROM milestone WHERE project_id = :project AND name = :name")
                .param("project", s.projectId()).param("name", name).query(String.class).single();
    }

    private static BatchOpInput.Milestone change(Scenario s, String name, BatchOpInput.@Nullable MilestoneItems link,
            BatchOpInput.@Nullable MilestoneItems unlink) {
        return new BatchOpInput.Milestone(s.projectId(), name, Scenario.REASON, false, null, link, unlink);
    }

    private static BatchOpInput.MilestoneItems issues(String... ids) {
        return new BatchOpInput.MilestoneItems(List.of(ids), null, null);
    }

    private static BatchOpInput.Milestone renameTwo(Scenario s, String milestoneId) {
        return new BatchOpInput.Milestone(s.projectId(), "two", Scenario.REASON, false, milestoneId, null, null, null, null, null,
                null, s.readMilestone(milestoneId).version());
    }

    private static void batch(Scenario s, BatchOpInput... operations) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(operations));
    }

    private static long recordCase(Scenario s, String issue) {
        return s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR,
                new RecordCaseCommand(Scenario.uuid(), issue, "seen", Scenario.REASON, null, null, null)).historyId();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9862")
    @Test
    @DisplayName("a row has every milestone of its record at that time, the unlink row the removed one too, and a rename changes no earlier row")
    void theMilestonesOfThatTime(Scenario s) {
        twoMilestones(s);
        String issue = s.newIssue("i").id();
        long created = lastId(s);
        assertThat(milestonesOf(s, created)).isEmpty();
        batch(s, change(s, ONE, issues(issue), null));
        batch(s, change(s, TWO, issues(issue), null));
        long observed = recordCase(s, issue);
        batch(s, renameTwo(s, milestoneId(s, TWO)));
        batch(s, change(s, ONE, null, issues(issue)));
        long deliverable = s.deliver(Scenario.AUTHOR, issue, Scenario.ref('a')).historyId();

        assertThat(rowsOf(s, issue, created)).as("the links, the unlink and the edit that came with the deliverable")
                .containsExactly(List.of(ONE), List.of(ONE, TWO), List.of(ONE, "two"), List.of("two"));
        assertThat(milestonesOf(s, observed)).as("a case has the milestones of its issue").containsExactly(ONE, TWO);
        assertThat(milestonesOf(s, deliverable)).as("so has a deliverable").containsExactly("two");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9863")
    @Test
    @DisplayName("the rows of a batch, which are written together at its end, have the milestones and the names as they were after their own operation")
    void eachOperationOfABatchHasItsOwnState(Scenario s) {
        twoMilestones(s);
        String issue = s.newIssue("i").id();
        long before = lastId(s);
        String two = milestoneId(s, TWO);

        batch(s, new BatchOpInput.RecordCase(issue, "seen", Scenario.REASON, null, null, null, null),
                change(s, ONE, issues(issue), null), change(s, TWO, issues(issue), null), renameTwo(s, two),
                change(s, ONE, null, issues(issue)));

        assertThat(rowsOf(s, issue, before)).containsExactly(List.of(ONE), List.of(ONE, TWO), List.of(ONE, "two"));
        assertThat(rowsOf(s, two, before)).containsExactly(List.of("two"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9864")
    @Test
    @DisplayName("a link between two records and its correction have the milestones of both, and a criterion that moves has the one it left and the one it joined")
    void linksAndMoves(Scenario s) {
        twoMilestones(s);
        String issue = s.newIssue("i").id();
        String task = s.newTask("t").id();
        batch(s, change(s, ONE, issues(issue), null),
                change(s, TWO, new BatchOpInput.MilestoneItems(null, null, List.of(task)), null));

        long link = s.bean(LinkService.class).link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "issue_task", issue, task, Scenario.REASON, null)).historyId();
        long correction = s.bean(CorrectService.class).correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), link, Scenario.REASON)).historyId();
        assertThat(milestonesOf(s, link)).containsExactly(ONE, TWO);
        assertThat(milestonesOf(s, correction)).containsExactly(ONE, TWO);

        String criterion = s.newCriterion("c", ONE, "c").id();
        long created = lastId(s);
        assertThat(milestonesOf(s, created)).containsExactly(ONE);
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("criterion", criterion, 1, Map.of("milestone", TWO)));
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("criterion", criterion, 2, Map.of("criterion_text", "other")));
        assertThat(rowsOf(s, criterion, created)).containsExactly(List.of(ONE, TWO), List.of(TWO));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9865")
    @Test
    @DisplayName("a record that leaves the project: its rows there keep the milestones, the row of each removed link names it, and the rows in the new project have none")
    void aRecordThatLeavesTheProject(Scenario s) {
        twoMilestones(s);
        // an id of its own: a record with a number of the project never leaves it
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", s.code() + ":moved", s.taskFields("t"))).id();
        batch(s, change(s, ONE, new BatchOpInput.MilestoneItems(null, null, List.of(task)), null));
        long linked = lastId(s);
        String other = s.otherProject();
        s.grant(Scenario.AUTHOR, other, "task");

        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("task", task, 1, Map.of("project_id", other)));

        assertThat(milestonesOf(s, linked)).containsExactly(ONE);
        assertThat(rowsOf(s, task, linked)).containsExactlyInAnyOrder(List.of(), List.of(ONE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9866")
    @Test
    @DisplayName("a rename that waits for the numbers of the history, and a write that holds them and checks the milestone, both end")
    void aRenameTakesTheNumbersBeforeTheMilestone(Scenario s) throws Exception {
        twoMilestones(s);
        String issue = s.newIssue("i").id();
        batch(s, change(s, ONE, issues(issue), null));
        String one = milestoneId(s, ONE);
        // a write that has its numbers and has not checked its milestone yet
        HeldTransaction<Integer> writer = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("UPDATE id_counter SET issued_no = issued_no WHERE name = 'HISTORY'").update());
        int pid = writer.awaitHeld();
        Future<?> rename = Parallel.start(() -> {
            s.bean(MilestoneService.class).update(s.projectId(), s.readMilestone(one), "one", null);
            return Boolean.TRUE;
        });
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> rename.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), pid) > 0);

        assertThat(rename.isDone()).as("the rename waits for the numbers").isFalse();
        assertThat(s.ctx().tx(() -> s.ctx().jdbc().sql("SELECT id FROM milestone WHERE id = :id FOR KEY SHARE NOWAIT")
                .param("id", one).query(String.class).list())).as("and holds no milestone that the write could need").containsExactly(one);
        writer.release();
        rename.get(60, TimeUnit.SECONDS);
        assertThat(milestonesOf(s, recordCase(s, issue))).containsExactly("one");
    }

    private static BatchOpInput.RecordVerification verification(Scenario s, RecordVerificationCommand.TargetInput... targets) {
        return new BatchOpInput.RecordVerification(s.projectId(), List.of(targets), "read the change",
                List.of(new RecordVerificationCommand.ItemInput("the change", null, null, null, "PASS")), "PASS", Scenario.REASON,
                null, null, null);
    }

    private static long lastVerification(Scenario s) {
        return s.ctx().jdbc().sql("SELECT MAX(id) FROM history WHERE entity = 'VERIFICATION' AND op = 'CREATE' AND project_id = :project")
                .param("project", s.projectId()).query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9867")
    @Test
    @DisplayName("a verification record has the milestones of all its targets as they were at its own operation of the batch, and its retraction those of the time of the retraction")
    void aVerificationHasTheMilestonesOfItsTargets(Scenario s) {
        twoMilestones(s);
        s.ensureMilestone("3.0");
        s.grant(Scenario.AUTHOR, s.projectId(), "verification_record");
        String issue = s.newIssue("i").id();
        String task = s.newTask("t").id();
        String spec = s.newSpec("s").id();
        String without = s.newIssue("in no milestone").id();
        batch(s, change(s, ONE, issues(issue), null),
                change(s, TWO, new BatchOpInput.MilestoneItems(null, null, List.of(task)), null));

        batch(s, verification(s, new RecordVerificationCommand.TargetInput("issue", issue),
                        new RecordVerificationCommand.TargetInput("task", task),
                        new RecordVerificationCommand.TargetInput("spec", spec)),
                change(s, "3.0", new BatchOpInput.MilestoneItems(null, List.of(spec), null), null),
                change(s, ONE, null, issues(issue)));

        long recorded = lastVerification(s);
        assertThat(milestonesOf(s, recorded)).as("before the links that the batch changed after it").containsExactly(ONE, TWO);
        long retracted = s.bean(CorrectService.class).correct(Scenario.REVIEWER,
                new CorrectCommand(Scenario.uuid(), recorded, Scenario.REASON)).historyId();
        assertThat(milestonesOf(s, retracted)).containsExactly(TWO, "3.0");
        assertThat(milestonesOf(s, recorded)).containsExactly(ONE, TWO);

        batch(s, change(s, ONE, issues(issue), null),
                verification(s, new RecordVerificationCommand.TargetInput("issue", issue)));
        long again = lastVerification(s);
        assertThat(milestonesOf(s, again)).as("after the link that the batch made before it").containsExactly(ONE);
        long byTheOwner = s.bean(ConsoleRetractionService.class).retract(TestOwners.OWNER, Scenario.uuid(),
                verificationOf(s, again), Scenario.REASON).historyId();
        assertThat(milestonesOf(s, byTheOwner)).as("the retraction at the console").containsExactly(ONE);

        batch(s, verification(s, new RecordVerificationCommand.TargetInput("issue", without)));
        assertThat(milestonesOf(s, lastVerification(s))).isEmpty();
    }

    private static String verificationOf(Scenario s, long historyId) {
        return s.ctx().jdbc().sql("SELECT entity_id FROM history WHERE id = :id").param("id", historyId).query(String.class).single();
    }

    private static long counter(Scenario s, Counter counter) {
        return s.ctx().jdbc().sql("SELECT issued_no FROM id_counter WHERE name = :name").param("name", counter.name())
                .query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9868")
    @Test
    @DisplayName("a rename, a new description and a move of a milestone take one number for their history row and leave no number of a history row, a deliverable or a case unused")
    void noNumberIsLeftUnused(Scenario s) {
        twoMilestones(s);
        String one = milestoneId(s, ONE);
        String issue = s.newIssue("i").id();
        long rows = lastId(s);
        assertThat(counter(s, Counter.HISTORY)).isEqualTo(rows);
        long cases = counter(s, Counter.ISSUE_CASE);
        long deliverables = counter(s, Counter.DELIVERABLE);
        MilestoneService console = s.bean(MilestoneService.class);

        console.update(s.projectId(), s.readMilestone(one), "one", null);
        console.update(s.projectId(), s.readMilestone(one), "one", "described");
        batch(s, renameTwo(s, milestoneId(s, TWO)));
        batch(s, new BatchOpInput.Milestone(s.projectId(), null, Scenario.REASON, false, one, "described again", null, null, null,
                null, null, s.readMilestone(one).version()));
        batch(s, new BatchOpInput.Milestone(s.projectId(), null, Scenario.REASON, false, one, null, null, null, null, null, "last",
                s.readMilestone(one).version()));

        assertThat(s.ctx().jdbc().sql("SELECT id FROM history WHERE id > :after ORDER BY id").param("after", rows)
                .query(Long.class).list()).containsExactly(rows + 1, rows + 2, rows + 3, rows + 4, rows + 5);
        assertThat(recordCase(s, issue)).isEqualTo(rows + 6);
        assertThat(counter(s, Counter.ISSUE_CASE)).isEqualTo(cases + 1);
        assertThat(counter(s, Counter.DELIVERABLE)).isEqualTo(deliverables);
    }
}
