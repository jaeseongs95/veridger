// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchResult;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.CorrectResult;
import org.veridger.application.write.WriteResult.LinkResult;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;

/**
 * Real-database coverage tests for {@code BatchLockPlanner} and {@code CorrectOperation} exercising all entity types,
 * link kinds, hierarchy/project moves, merged-issue corrections, beforeData/changes/fallback resolution, and batch
 * endpoint discovery.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CorrectAndBatchCoverageTest {

    /** The only column of the rows that {@code sql} reads. */
    private static List<@Nullable String> rows(Scenario s, String sql, Object... params) {
        return s.ctx().jdbc().sql(sql).params(params).query(String.class).list();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8182")
    @Test
    @DisplayName("SVC-BAT-20 a batch does every operation it holds, across all entity types and link kinds: saves, cases, "
            + "deliverables, links, corrections and transitions; an unknown entity, target or link kind is refused with its path")
    void batchLockPlannerAllOperationsAndLinkKinds(Scenario s) {
        SaveResult issueA = s.newIssue("batch-issue-a");
        SaveResult issueB = s.newIssue("batch-issue-b");
        SaveResult specA = s.newSpec("batch-spec-a");
        SaveResult specB = s.newSpec("batch-spec-b");
        SaveResult taskA = s.newTask("batch-task-a");

        // Batch 1: Save creates with explicit IDs + updates (including spec hierarchy parent_id) + all 7 link kinds
        // + RecordCase + RecordDeliverable (issue/spec/task) + Correct (issue/spec/task)
        BatchResult r1 = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Save("spec", Fields.of(s.specFields("created-spec-explicit")), Scenario.REASON,
                        s.specId(3), 0L),
                new BatchOpInput.Save("task", Fields.of(s.taskFields("created-task-explicit")), Scenario.REASON,
                        s.taskId(2), 0L),
                new BatchOpInput.Save("issue", Fields.of(Map.of("title", "updated-issue-a")), Scenario.REASON,
                        issueA.id(), 1L),
                new BatchOpInput.Save("spec", Fields.of(Map.of("title", "updated-spec-b", "parent_id", specA.id())),
                        Scenario.REASON, specB.id(), 1L),
                new BatchOpInput.Save("task", Fields.of(Map.of("title", "updated-task-a")), Scenario.REASON,
                        taskA.id(), 1L),
                new BatchOpInput.RecordCase(issueA.id(), "obs in batch", Scenario.REASON, null, null, null, null),
                new BatchOpInput.RecordDeliverable("issue", issueA.id(), "code_change", Scenario.ref('1'),
                        Scenario.REASON, "org/repo", "issue deliv", null, null, null, null, s.archivedAttachment(Scenario.AUTHOR)),
                new BatchOpInput.RecordDeliverable("spec", specA.id(), "document", Scenario.ref('2'),
                        Scenario.REASON, "org/repo", "spec deliv", null, null, null, null, s.archivedAttachment(Scenario.AUTHOR)),
                new BatchOpInput.RecordDeliverable("task", taskA.id(), "code_change", Scenario.ref('3'),
                        Scenario.REASON, "org/repo", "task deliv", null, null, null, null, s.archivedAttachment(Scenario.AUTHOR)),
                new BatchOpInput.Link("issue_task", issueA.id(), taskA.id(), Scenario.REASON, false),
                new BatchOpInput.Link("issue_spec", issueA.id(), specA.id(), Scenario.REASON, false),
                new BatchOpInput.Link("spec_task", specA.id(), taskA.id(), Scenario.REASON, false),
                new BatchOpInput.Link("blocks", issueA.id(), issueB.id(), Scenario.REASON, false),
                new BatchOpInput.Correct(issueA.historyId(), Scenario.REASON, null),
                new BatchOpInput.Correct(specA.historyId(), Scenario.REASON, null),
                new BatchOpInput.Correct(taskA.historyId(), Scenario.REASON, null)));
        assertThat(r1.count()).isEqualTo(16);
        assertThat(List.of(s.spec(s.specId(3)).title(), s.task(s.taskId(2)).title(), s.issue(issueA.id()).title(),
                s.spec(specB.id()).title(), s.task(taskA.id()).title())).containsExactly("created-spec-explicit",
                        "created-task-explicit", "updated-issue-a", "updated-spec-b", "updated-task-a");
        assertThat(Objects.requireNonNull(s.spec(specB.id()).parentId()).value()).isEqualTo(specA.id());
        assertThat(rows(s, "SELECT observation FROM issue_case WHERE issue_id = ?", issueA.id())).containsExactly("obs in batch");
        assertThat(rows(s, "SELECT summary FROM deliverable WHERE target_id IN (?, ?, ?)", issueA.id(), specA.id(), taskA.id()))
                .containsExactlyInAnyOrder("issue deliv", "spec deliv", "task deliv");
        assertThat(rows(s, "SELECT task_id FROM issue_task WHERE issue_id = ?", issueA.id())).containsExactly(taskA.id());
        assertThat(rows(s, "SELECT spec_id FROM issue_spec WHERE issue_id = ?", issueA.id())).containsExactly(specA.id());
        assertThat(rows(s, "SELECT task_id FROM spec_task WHERE spec_id = ?", specA.id())).containsExactly(taskA.id());
        assertThat(rows(s, "SELECT kind FROM issue_relation WHERE a = ? AND b = ?", issueA.id(), issueB.id()))
                .containsExactly("blocks");
        assertThat(r1.results().subList(13, 16)).extracting(result -> ((CorrectResult) result).corrects())
                .containsExactly(issueA.historyId(), specA.historyId(), taskA.historyId());

        // Batch 2: Transitions across issue (MERGED with mergedInto), spec, task
        SaveResult issueMergeSrc = s.newIssue("merge-src");
        SaveResult issueMergeDst = s.newIssue("merge-dst");
        BatchResult r2 = s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Transition("issue", issueMergeSrc.id(), 1L, "MERGED", Scenario.REASON,
                        null, null, issueMergeDst.id(), null),
                new BatchOpInput.Transition("spec", specA.id(), s.spec(specA.id()).version(), "ACTIVE", Scenario.REASON,
                        null, null, null, null),
                new BatchOpInput.Transition("task", taskA.id(), s.task(taskA.id()).version(), "ACTIVE", Scenario.REASON,
                        null, null, null, null)));
        assertThat(r2.count()).isEqualTo(3);
        assertThat(s.stateOf(HistoryEntity.ISSUE, issueMergeSrc.id())).isEqualTo("MERGED");
        assertThat(Objects.requireNonNull(s.issue(issueMergeSrc.id()).mergedInto()).value()).isEqualTo(issueMergeDst.id());
        assertThat(s.stateOf(HistoryEntity.SPEC, specA.id())).isEqualTo("ACTIVE");
        assertThat(s.stateOf(HistoryEntity.TASK, taskA.id())).isEqualTo("ACTIVE");

        // Batch 3: Invalid entity/targetEntity/link kind hit BatchLockPlanner's defensive discovery/target guards
        Expect.refused(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Save("unknown_entity", Fields.of(Map.of("title", "x")), Scenario.REASON, null, 0L))),
                "ops[0].entity", ValidationReason.UNKNOWN_VALUE, "unknown_entity");
        Expect.refused(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Transition("unknown_entity", "X-1", 1L, "OPEN", Scenario.REASON,
                        null, null, null, null))), "ops[0].entity", ValidationReason.UNKNOWN_VALUE, "unknown_entity");
        Expect.refused(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.RecordDeliverable("unknown_target", "X-1", "code_change", Scenario.ref('4'),
                        Scenario.REASON, "org/repo", "bad", null, null, null, null, null))), "ops[0].target_entity",
                ValidationReason.UNKNOWN_VALUE, "unknown_target");
        Expect.refused(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Link("", issueA.id(), taskA.id(), Scenario.REASON, false))), "ops[0].kind",
                ValidationReason.UNKNOWN_VALUE, "");
        Expect.refused(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.Correct(null, Scenario.REASON, null))), "ops[0].history_id", ValidationReason.REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8183")
    @Test
    @DisplayName("SVC-COR-20 CorrectOperation covers merged issues, deliverables, spec_task beforeData/active/unlinked/fallback paths")
    void correctOperationCoversAllEntityAndCompositeLinkPaths(Scenario s) {
        SaveResult issueA = s.newIssue("cor-issue-a");
        SaveResult issueB = s.newIssue("cor-issue-b");
        SaveResult specA = s.newSpec("cor-spec-a");
        SaveResult taskA = s.newTask("cor-task-a");

        CorrectService correctService = s.bean(CorrectService.class);
        LinkService linkService = s.bean(LinkService.class);
        RecordDeliverableService delivService = s.bean(RecordDeliverableService.class);

        // 1. Null history_id validation
        Expect.refused(() -> correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), null, Scenario.REASON)), "history_id", ValidationReason.REQUIRED);

        // 2. MERGED issue transition correction (resolves both issueA and mergedInto=issueB)
        long mergeHistoryId = s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(
                Scenario.uuid(), "issue", issueA.id(), 1L, "MERGED", Scenario.REASON, null, null, issueB.id(), null,
                null, null, null, null, null))
                .historyId();
        assertThat(correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), mergeHistoryId, Scenario.REASON)).corrects())
                .isEqualTo(mergeHistoryId);

        // 3. Deliverables for spec and task (changes path)
        RecordDeliverableResult specDeliv = delivService.recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "spec", specA.id(), "document", Scenario.ref('a'),
                        Scenario.REASON, "org/repo", "spec doc", null, null, null, null, null)));
        RecordDeliverableResult taskDeliv = delivService.recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "task", taskA.id(), "code_change", Scenario.ref('b'),
                        Scenario.REASON, "org/repo", "task fix", null, null, null, null, null)));
        assertThat(correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), specDeliv.historyId(), Scenario.REASON)).corrects())
                .isEqualTo(specDeliv.historyId());
        assertThat(correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), taskDeliv.historyId(), Scenario.REASON)).corrects())
                .isEqualTo(taskDeliv.historyId());

        // 4. spec_task link -> unlink -> correct BOTH unlink (beforeData path) and original link (key and owner_key path)
        LinkResult stLink = linkService.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "spec_task", specA.id(), taskA.id(), Scenario.REASON, false));
        LinkResult stUnlink = linkService.link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "spec_task", specA.id(), taskA.id(), Scenario.REASON, true));
        assertThat(correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), stUnlink.historyId(), Scenario.REASON)).corrects())
                .isEqualTo(stUnlink.historyId());
        assertThat(correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), stLink.historyId(), Scenario.REASON)).corrects())
                .isEqualTo(stLink.historyId());

        // 6. Rows written without owner_key and without the endpoints in their changes: the key alone is read
        long delivEntitySpec = insertLegacyHistory(s, "DELIVERABLE", "spec:" + specA.id() + "@document:ref1");
        assertThat(correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), delivEntitySpec, Scenario.REASON)).corrects())
                .isEqualTo(delivEntitySpec);

        long delivEntityPlainIssue = insertLegacyHistory(s, "DELIVERABLE", issueB.id() + "@ref2");
        assertThat(correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), delivEntityPlainIssue, Scenario.REASON)).corrects())
                .isEqualTo(delivEntityPlainIssue);

        // Malformed composite entity_ids return VALIDATION_FAILED / NOT_FOUND cleanly without crashing
        long badIssueTask = insertLegacyHistory(s, "ISSUE_TASK", "no-pipe");
        long badIssueSpec = insertLegacyHistory(s, "ISSUE_SPEC", "no-pipe");
        long badSpecTask = insertLegacyHistory(s, "SPEC_TASK", "no-pipe");
        long badRelation = insertLegacyHistory(s, "ISSUE_RELATION", "no-pipe");
        long missingSpecTask = insertLegacyHistory(s, "SPEC_TASK", "ZZZ-S-9999|ZZZ-T-9999");

        Expect.refused(() -> correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), badIssueTask, Scenario.REASON)), "history_id",
                ValidationReason.HISTORY_KEY_UNREADABLE, "issue_task");
        Expect.refused(() -> correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), badIssueSpec, Scenario.REASON)), "history_id",
                ValidationReason.HISTORY_KEY_UNREADABLE, "issue_spec");
        Expect.refused(() -> correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), badSpecTask, Scenario.REASON)), "history_id",
                ValidationReason.HISTORY_KEY_UNREADABLE, "spec_task");
        Expect.refused(() -> correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), badRelation, Scenario.REASON)), "history_id",
                ValidationReason.HISTORY_KEY_UNREADABLE, "issue_relation");
        Expect.fails(() -> correctService.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), missingSpecTask, Scenario.REASON)), LookupCode.NOT_FOUND);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10326")
    @Test
    @DisplayName("a row of a release criterion or of its link, which an earlier release wrote, cannot be corrected")
    void rowsOfReleaseCriteriaCannotBeCorrected(Scenario s) {
        long criterion = insertLegacyHistory(s, "CRITERION", "P-C-1");
        long link = insertLegacyHistory(s, "CRITERION_LINK", "P-C-1|P-T-0001");
        long before = s.ctx().jdbc().sql("SELECT COUNT(*) FROM history").query(Long.class).single();

        for (long row : new long[] {criterion, link}) {
            ValidationIssue refused = Expect.firstIssue(Expect.failure(() -> s.bean(CorrectService.class).correct(
                    Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), row, Scenario.REASON)),
                    ValidationCode.VALIDATION_FAILED));
            assertThat(refused.path()).isEqualTo("history_id");
            assertThat(refused.reason()).isEqualTo(ValidationReason.CANNOT_BE_SAVED);
        }

        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM history").query(Long.class).single()).isEqualTo(before);
    }

    private static long insertLegacyHistory(Scenario s, String entity, String entityId) {
        long nextId = s.ctx().tx(() -> s.bean(org.veridger.database.repository.IdAllocator.class)
                .next(org.veridger.database.repository.Counter.HISTORY));
        s.ctx().jdbc().sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op, changes, reason, operation_key)
                VALUES (?, CURRENT_TIMESTAMP, ?, 'ledger_app', 'DECLARED', ?, ?, 'LINK', '{}', 'legacy test row', ?)
                """)
                .param(nextId)
                .param(Scenario.AUTHOR)
                .param(entity)
                .param(entityId)
                .param(Scenario.uuid())
                .update();
        return nextId;
    }
}
