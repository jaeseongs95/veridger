// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.TestStanding;
import org.veridger.testing.TestOwners;

/**
 * A link counts only the results published after its {@code linked_seq}. A case that a sync disables and enables again keeps
 * its last result, and its link starts again at the newest publish sequence: when that last result is the newest published one,
 * the two sequences are equal, and the result is not counted. Every count of the standings is checked on that edge, with the CI
 * gate on and off: the standings of the milestone, the standings of a scope, the unmet preview, and the attention queue of a
 * failure after a completion. A disabled link is never a member of the count of a scope.
 */
@LedgerServiceTest
class LinkedSeqBoundaryTest {

    private static final String MILESTONE = "15.3.0";

    @Test
    @DisplayName("TCM-SEQ-01: with test_ci_gate Y, a result published at the linked_seq of a link is not counted by the standings of the milestone or of a scope, the unmet preview or the attention queue, and a disabled link is no member of a scope count")
    void resultsAtTheLinkedSeqDoNotCountWithTheCiGate(Scenario s) {
        resultsAtTheLinkedSeqDoNotCount(s, "Y");
    }

    @Test
    @DisplayName("TCM-SEQ-02: with test_ci_gate N (the results that CI did not report), a result published at the linked_seq of a link is not counted by the standings of the milestone or of a scope, the unmet preview or the attention queue, and a disabled link is no member of a scope count")
    void resultsAtTheLinkedSeqDoNotCountWithoutTheCiGate(Scenario s) {
        resultsAtTheLinkedSeqDoNotCount(s, "N");
    }

    private static void resultsAtTheLinkedSeqDoNotCount(Scenario s, String ciGate) {
        attribute(s, "test_cases", "Y");
        attribute(s, "test_ci_gate", ciGate);
        s.ensureMilestone(MILESTONE);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
        String milestone = s.ctx().jdbc().sql("SELECT id FROM milestone WHERE project_id = ? AND name = ?")
                .params(s.projectId(), MILESTONE).query(String.class).single();
        TestStandings standings = s.bean(TestStandings.class);

        sync(s, Map.of("b::one", false, "b::two", false, "b::twin", false, "b::three", true));
        String one = caseId(s, "b::one");
        String three = caseId(s, "b::three");
        // the scope of the task holds b::two and b::twin, so it keeps a member while b::two is disabled
        publish(s, "PASS", "b::two", "b::twin");
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("gated work")), Scenario.REASON, MILESTONE)).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestScope(
                s.projectId(), "task", task, "add", null, null, null, "PREFIX", "b::tw", null, Scenario.REASON)));
        later(s);
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task", task,
                s.task(task).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, null));

        // b::one passes in the newest run, then a sync disables it and enables it again: its link starts at that run
        publish(s, "PASS", "b::one");
        assertThat(standings.of(s.projectId(), milestone).get(one)).isEqualTo(TestStanding.MET);
        sync(s, Map.of("b::one", true));
        sync(s, Map.of("b::one", false));
        assertThat(linkedSeq(s, one)).as("the edge under test: the link starts at the sequence of the kept result")
                .isEqualTo(stateSeq(s, one));

        assertThat(standings.of(s.projectId(), milestone).get(one)).isEqualTo(TestStanding.NOT_RUN);
        Map<String, TestStanding> scoped = standings.ofScope(s.projectId(), milestone, List.of(one, three), null);
        assertThat(scoped).containsEntry(one, TestStanding.NOT_RUN).doesNotContainKey(three);
        assertThat(standings.unmetPreview(s.projectId(), milestone, 10))
                .anySatisfy(u -> {
                    assertThat(u.caseId()).isEqualTo(one);
                    assertThat(u.standing()).isEqualTo(TestStanding.NOT_RUN);
                });

        // a sync disables b::two (met, so the scope may lose it), it fails after the completion in the newest run while
        // disabled, and a sync enables it again: the failure is at the start of the link, so the task is not in the queue
        sync(s, Map.of("b::two", true));
        publish(s, "FAIL", "b::two");
        sync(s, Map.of("b::two", false));
        String two = caseId(s, "b::two");
        assertThat(linkedSeq(s, two)).isEqualTo(stateSeq(s, two));
        assertThat(s.count("SELECT COUNT(*) FROM test_scope_member WHERE project_id = ? AND owner_id = ? AND case_id = ?",
                s.projectId(), task, two)).as("the case is a member of the scope again").isEqualTo(1);
        assertThat(queue(s)).isEmpty();
        // a failure published after the start of the link puts it there
        publish(s, "FAIL", "b::two");
        assertThat(queue(s)).containsExactly(task);
    }

    private static void attribute(Scenario s, String name, String value) {
        s.bean(ProjectAttributeService.class).set(s.projectId(), List.of(new ProjectAttrInput(name, List.of(value), null)),
                null, TestOwners.OWNER);
    }

    private static void sync(Scenario s, Map<String, Boolean> disabledByRef) {
        later(s);
        s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, null, null, disabledByRef.entrySet().stream()
                        .sorted(Map.Entry.comparingByKey())
                        .map(e -> new CaseInput("UNIT", e.getKey(), e.getKey(), "Verify " + e.getKey(), null, null, null,
                                null, "junit", null, null, e.getValue()))
                        .toList(),
                List.of(), "commit abc", Scenario.REASON));
    }

    private static void publish(Scenario s, String outcome, String... keys) {
        later(s);
        List<ResultInput> results = Stream.of(keys).map(k -> new ResultInput(null, k, outcome, null, null, 5L, null)).toList();
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, "linux", results, Scenario.REASON));
    }

    private static String caseId(Scenario s, String testRef) {
        return s.ctx().jdbc().sql("SELECT id FROM test_case WHERE project_id = ? AND test_ref = ?")
                .params(s.projectId(), testRef).query(String.class).single();
    }

    private static long linkedSeq(Scenario s, String caseId) {
        return s.count("SELECT linked_seq FROM test_case_milestone WHERE project_id = ? AND case_id = ?", s.projectId(),
                caseId);
    }

    private static long stateSeq(Scenario s, String caseId) {
        return s.count("SELECT publish_seq FROM test_case_state WHERE project_id = ? AND case_id = ?", s.projectId(), caseId);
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
