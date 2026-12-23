// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * the planner of a batch reads each entity that the operations name once, however many operations name it. The locks that it
 * takes, the entities that it pins and the grants that it authorizes are the same as before: the discovery is read-only and runs
 * before any operation, so an id that an earlier operation found need not be looked up again.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class BatchLockPlannerTest {

    /** One round of operations that name an issue, a specification, a task and a criterion. */
    private static List<BatchOpInput> round(String issue, String spec, String task, String criterion) {
        return List.of(
                new BatchOpInput.RecordCase(issue, "seen", Scenario.REASON, null, null, null, null),
                new BatchOpInput.Transition("spec", spec, 1L, "ACTIVE", Scenario.REASON, null, null, null, null),
                new BatchOpInput.RecordDeliverable("task", task, "code_change", Scenario.ref('a'), Scenario.REASON, "repo/e2e",
                        "summary", null, null, null, null, null),
                new BatchOpInput.Link("criterion_task", criterion, task, Scenario.REASON, null),
                new BatchOpInput.Link("issue_spec", issue, spec, Scenario.REASON, null));
    }

    private static List<BatchOpInput> rounds(int count, String issue, String spec, String task, String criterion) {
        List<BatchOpInput> ops = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ops.addAll(round(issue, spec, task, criterion));
        }
        return ops;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8898")
    @Test
    @DisplayName("the entities named by 1, 10 and 33 rounds of operations are pinned and authorized the same, and the planner reads them with the same statements")
    void theStatementsOfThePlannerDoNotGrowWithTheOperations(Scenario s) {
        String issue = s.newIssue("planner issue").id();
        String spec = s.newSpec("planner spec").id();
        String task = s.newTask("planner task").id();
        String criterion = s.newCriterion("1", "m", "c").id();
        BatchLockPlanner planner = s.bean(BatchLockPlanner.class);
        AuthorId author = AuthorId.of(Scenario.AUTHOR);
        int[] counts = {1, 10, 33};
        int[] statements = new int[counts.length];

        for (int k = 0; k < counts.length; k++) {
            List<BatchOpInput> ops = rounds(counts[k], issue, spec, task, criterion);
            s.ctx().spy().clear();
            BatchBuffer buffer = s.ctx().tx(() -> planner.acquireLocks(author, ops));
            statements[k] = s.ctx().spy().statements().size();

            assertThat(buffer.hasPinnedIssue(IssueId.of(issue))).as("%d rounds: the issue", counts[k]).isTrue();
            assertThat(buffer.hasPinnedSpec(SpecId.of(spec))).as("the specification").isTrue();
            assertThat(buffer.hasPinnedTask(TaskId.of(task))).as("the task").isTrue();
            assertThat(buffer.hasPinnedCriterion(CriterionId.of(criterion))).as("the criterion").isTrue();
        }

        assertThat(statements[1]).as("10 rounds read as much as 1 round").isEqualTo(statements[0]);
        assertThat(statements[2]).as("33 rounds read as much as 1 round").isEqualTo(statements[0]);

        List<BatchOpInput> unknown = List.of(
                new BatchOpInput.RecordCase("ZZZ-I-9999", "nothing", Scenario.REASON, null, null, null, null));
        assertThat(s.ctx().tx(() -> planner.acquireLocks(author, unknown)).hasPinnedIssue(IssueId.of("ZZZ-I-9999")))
                .as("an id that does not exist is not pinned").isFalse();
    }
}
