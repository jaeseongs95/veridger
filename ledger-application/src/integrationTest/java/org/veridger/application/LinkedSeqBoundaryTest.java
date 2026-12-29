// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.ci.CiAuthService;
import org.veridger.application.ci.CiCaller;
import org.veridger.application.ci.CiTokenService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.AttentionService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.rule.MilestoneCaseView;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.testing.TestOwners;

/**
 * A link counts only the results published after its {@code linked_seq}. A case that a sync disables and enables again keeps
 * its last result, and its link starts again at the newest published sequence: when that last result is the newest published one,
 * the two sequences are equal, and the result is not counted. Every count of the standings is checked on that edge, with the CI
 * gate on and off: the standings of the milestone, the standings of a scope, the unmet preview, and the attention queue of a
 * failure after a completion. A disabled link is never a member of the count of a scope.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class LinkedSeqBoundaryTest {

    private static final String MILESTONE = "15.3.0";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9877")
    @Test
    @DisplayName("TCM-SEQ-01: with test_ci_gate Y, a result published at the linked_seq of a link is not counted by the standings of the milestone or of a scope, the unmet preview or the attention queue, and a disabled link is no member of a scope count")
    void resultsAtTheLinkedSeqDoNotCountWithTheCiGate(Scenario s) {
        resultsAtTheLinkedSeqDoNotCount(s, "Y");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9878")
    @Test
    @DisplayName("TCM-SEQ-02: with test_ci_gate N (the results that CI did not report), a result published at the linked_seq of a link is not counted by the standings of the milestone or of a scope, the unmet preview or the attention queue, and a disabled link is no member of a scope count")
    void resultsAtTheLinkedSeqDoNotCountWithoutTheCiGate(Scenario s) {
        resultsAtTheLinkedSeqDoNotCount(s, "N");
    }

    private static void resultsAtTheLinkedSeqDoNotCount(Scenario s, String ciGate) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "test_ci_gate", ciGate);
        String milestone = s.ctx().jdbc().sql("SELECT id FROM milestone WHERE project_id = ? AND name = ?")
                .params(s.projectId(), MILESTONE).query(String.class).single();
        TestStandings standings = s.bean(TestStandings.class);

        sync(s, Map.of("b::one", false, "b::two", false, "b::twin", false, "b::three", true));
        String one = TestRuns.caseId(s, "b::one");
        String two = TestRuns.caseId(s, "b::two");
        String three = TestRuns.caseId(s, "b::three");
        // the scope of the task holds b::two and b::twin, so it keeps a member while b::two is disabled
        publish(s, "PASS", "b::two", "b::twin");
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("gated work")), Scenario.REASON, MILESTONE)).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                TestRuns.rule(s, "task", task, null, "CASE", two),
                TestRuns.rule(s, "task", task, null, "CASE", TestRuns.caseId(s, "b::twin"))));
        later(s);
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task,
                s.task(task).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null, null, null, null));

        // b::one passes in the newest run, then a sync disables it and enables it again: its link starts at that run
        publish(s, "PASS", "b::one");
        assertThat(standings.of(s.projectId(), milestone).get(one)).isEqualTo(TestStanding.MET);
        sync(s, Map.of("b::one", true));
        sync(s, Map.of("b::one", false));
        assertThat(linkedSeq(s, one)).as("the edge under test: the link starts at the sequence of the kept result")
                .isEqualTo(stateSeq(s, one));

        assertThat(standings.of(s.projectId(), milestone).get(one)).isEqualTo(TestStanding.NOT_RUN);
        assertThat(standings.tally(s.projectId(), milestone)).as("the count in the database follows the same rule")
                .isEqualTo(TestTally.of(standings.of(s.projectId(), milestone).values()));
        Map<String, TestStanding> scoped = standings.ofScope(s.projectId(), milestone, List.of(one, three), null);
        assertThat(scoped).containsEntry(one, TestStanding.NOT_RUN).doesNotContainKey(three);
        assertThat(standings.milestoneCases(s.projectId(), milestone, MilestoneCaseView.UNMET, null, "", 10).cases())
                .anySatisfy(u -> {
                    assertThat(u.caseId()).isEqualTo(one);
                    assertThat(u.standing()).isEqualTo(TestStanding.NOT_RUN);
                });

        // a sync disables b::two (met, so the scope may lose it), which takes no result while it is off, and enables it again
        sync(s, Map.of("b::two", true));
        assertThat(Expect.firstIssue(Expect.failure(() -> TestRuns.publish(s, MILESTONE, "FAIL", "b::two"),
                ValidationCode.VALIDATION_FAILED)).path()).isEqualTo("results[0]");
        sync(s, Map.of("b::two", false));
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_scope_member WHERE project_id = ? AND owner_id = ? AND case_id = ?").param(s.projectId()).param(task).param(two).query(Long.class).single()).as("the case is a member of the scope again").isEqualTo(1);
        assertThat(queue(s)).isEmpty();
        // a failure published after the start of the link puts the task into the queue
        publish(s, "FAIL", "b::two");
        assertThat(queue(s)).containsExactly(task);
        // 17.x took a result of a disabled case, so a stored link may start at a failure: that one does not count
        assertThat(s.ctx().jdbc().sql("UPDATE test_case_milestone SET linked_seq = ? WHERE project_id = ? AND case_id = ?")
                .param(stateSeq(s, two)).param(s.projectId()).param(two).update()).isEqualTo(1);
        assertThat(queue(s)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9879")
    @Test
    @DisplayName("TCM-SEQ-03: the attention queue of a failure after a completion reads the latest result of each case: without the CI gate the latest result CI did not report, with it the latest of all; it reads no result of a run, whatever the number of runs")
    void theQueueReadsTheLatestResultOfEachCaseForTheGate(Scenario s) {
        TestRuns.enable(s, MILESTONE);
        TestRuns.attribute(s, "test_ci_gate", "N");
        String milestone = s.ctx().jdbc().sql("SELECT id FROM milestone WHERE project_id = ? AND name = ?")
                .params(s.projectId(), MILESTONE).query(String.class).single();
        CiCaller ci = s.bean(CiAuthService.class).authenticateBearer(s.bean(CiTokenService.class).issue(
                new CiTokenService.IssueCommand(s.projectId(), milestone, "nightly runner", 30), TestOwners.OWNER)
                .rawToken()).orElseThrow();
        sync(s, Map.of("c::one", false));
        publish(s, "PASS", "c::one");
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("gated work")), Scenario.REASON, MILESTONE)).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(TestRuns.rule(s, "task", task, null, "CASE", TestRuns.caseId(s, "c::one"))));
        later(s);
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task,
                s.task(task).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null, null, null, null));
        assertThat(queue(s)).isEmpty();

        publish(s, "FAIL", "c::one");
        assertThat(queue(s)).as("a failure CI did not report").containsExactly(task);
        publishCaseOneAsCi(s, ci, milestone, "PASS");
        assertThat(queue(s)).as("a pass of CI does not count without the gate").containsExactly(task);
        publish(s, "PASS", "c::one");
        assertThat(queue(s)).isEmpty();
        publishCaseOneAsCi(s, ci, milestone, "FAIL");
        assertThat(queue(s)).as("a failure of CI does not count without the gate").isEmpty();
        TestRuns.attribute(s, "test_ci_gate", "Y");
        assertThat(queue(s)).as("with the gate the latest result of all is the failure of CI").containsExactly(task);
        publishCaseOneAsCi(s, ci, milestone, "PASS");
        assertThat(queue(s)).isEmpty();

        // the statement of the queue, as the server ran it (its project and row count bound again), plans no read of a
        // result or a run: its cost is a row a case whatever the number of runs
        s.ctx().spy().clear();
        queue(s);
        String statement = s.ctx().spy().statements().stream().filter(q -> q.contains("test_scope_member tm"))
                .findFirst().orElseThrow();
        assertThat(statement).endsWith("project_id = ? ORDER BY LENGTH(id), id FETCH FIRST ? ROWS ONLY");
        // its parameters (the states, the project and the row count) stay parameters: the generic plan is the plan of every
        // value they take, so the values bound here do not shape it (text for each but the last, the row count)
        long parameters = statement.chars().filter(c -> c == '?').count();
        List<Object> values = new java.util.ArrayList<>();
        for (long i = 1; i < parameters; i++) {
            values.add("x");
        }
        values.add(101);
        String plan = String.join("\n", s.ctx().jdbc().sql("EXPLAIN (GENERIC_PLAN) " + statement).params(values)
                .query(String.class).list());
        assertThat(plan).contains("test_case_state").doesNotContain("test_result", "test_run ");
    }

    private static void publishCaseOneAsCi(Scenario s, CiCaller ci, String milestone, String outcome) {
        later(s);
        s.bean(TestSyncService.class).resultsAsCi(ci, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), milestone, null, null, "ci-linux",
                List.of(TestRuns.result(s, "c::one", outcome)), Scenario.REASON));
    }

    private static void sync(Scenario s, Map<String, Boolean> disabledByTitle) {
        later(s);
        TestRuns.sync(s, MILESTONE, disabledByTitle.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(e -> TestRuns.test(s, e.getKey(), e.getValue())).toList());
    }

    private static void publish(Scenario s, String outcome, String... keys) {
        later(s);
        TestRuns.publish(s, MILESTONE, outcome, keys);
    }

    private static long linkedSeq(Scenario s, String caseId) {
        return s.ctx().jdbc().sql("SELECT linked_seq FROM test_case_milestone WHERE project_id = ? AND case_id = ?").param(s.projectId()).param(caseId).query(Long.class).single();
    }

    private static long stateSeq(Scenario s, String caseId) {
        return s.ctx().jdbc().sql("SELECT publish_seq FROM test_case_state WHERE project_id = ? AND case_id = ?").param(s.projectId()).param(caseId).query(Long.class).single();
    }

    private static List<String> queue(Scenario s) {
        return s.bean(AttentionService.class).attention(new AttentionQuery(s.projectId(), "DONE_THEN_FAILED", null, 100, null))
                .items().stream().map(AttentionService.Item::id).toList();
    }

    /** Moves the clock of the test a minute on, so the next write is later than the last. */
    private static void later(Scenario s) {
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
    }
}
