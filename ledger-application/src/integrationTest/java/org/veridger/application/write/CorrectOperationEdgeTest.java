// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.history.Snapshot;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Edge and fallback-resolution tests for {@link CorrectOperation} covering endpoint discovery, deliverable snapshots,
 * composite multi-pipe links, criterion link fallbacks, merged-issue changes, and correction chains.
 */
@LedgerServiceTest
class CorrectOperationEdgeTest {

    private static long insertHistory(Scenario s, String entity, String entityId, String op, String toState,
            String changesJson, String beforeJson, Long correctsId) {
        long nextId = s.bean(IdAllocator.class).next(Counter.HISTORY);
        s.ctx().jdbc().sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op,
                                     to_state, changes, before_data, reason, corrects_id, operation_key)
                VALUES (?, CURRENT_TIMESTAMP, ?, 'ledger_author', 'DECLARED', ?, ?, ?, ?, ?, ?,
                        'legacy test history row', ?, ?)
                """)
                .param(nextId)
                .param(Scenario.AUTHOR)
                .param(entity)
                .param(entityId)
                .param(op)
                .param(toState)
                .param(changesJson)
                .param(beforeJson)
                .param(correctsId)
                .param(Scenario.uuid())
                .update();
        return nextId;
    }

    @Test
    @DisplayName("Endpoint discovery returns empty for null or unknown history IDs and typed refs for all four entities")
    void referencedEndpointsCoversNullUnknownAndAllFourEntities(Scenario s) {
        SaveResult issue = s.newIssue("ref-issue");
        SaveResult spec = s.newSpec("ref-spec");
        SaveResult task = s.newTask("ref-task");
        SaveResult crit = s.newCriterion("re-1", "M1", "C1");

        CorrectOperation op = s.bean(CorrectOperation.class);
        assertThat(op.referencedEndpoints(null)).isEmpty();
        assertThat(op.referencedEndpoints(999_999_999L)).isEmpty();

        assertThat(op.referencedEndpoints(issue.historyId()))
                .containsExactly(new CorrectOperation.EndpointRef.IssueRef(IssueId.of(issue.id()), Scope.ISSUE_UPDATE));
        assertThat(op.referencedEndpoints(spec.historyId()))
                .containsExactly(new CorrectOperation.EndpointRef.SpecRef(SpecId.of(spec.id()), Scope.SPEC_UPDATE));
        assertThat(op.referencedEndpoints(task.historyId()))
                .containsExactly(new CorrectOperation.EndpointRef.TaskRef(TaskId.of(task.id()), Scope.TASK_UPDATE));
        assertThat(op.referencedEndpoints(crit.historyId())).containsExactly(
                new CorrectOperation.EndpointRef.CriterionRef(CriterionId.of(crit.id()), Scope.CRITERION_UPDATE));
    }

    @Test
    @DisplayName("Deliverable corrections resolve via before_data snapshot, changes fallback, and entity_id prefix patterns")
    void deliverableCorrectionsCoverSnapshotChangesAndEntityIdFallbacks(Scenario s) {
        SaveResult issue = s.newIssue("deliv-cor-issue");
        SaveResult spec = s.newSpec("deliv-cor-spec");
        SaveResult task = s.newTask("deliv-cor-task");

        RecordDeliverableService deliv = s.bean(RecordDeliverableService.class);
        CorrectService correct = s.bean(CorrectService.class);
        LedgerJson json = s.bean(LedgerJson.class);

        // Amend deliverables on issue, spec, and task so history rows carry before_data (Snapshot.DeliverableRow)
        deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "issue", issue.id(), "code_change", Scenario.ref('a'), Scenario.REASON,
                "repo/e2e", "issue sum", "chk-1", "failed", null, false)));
        RecordDeliverableResult issueEdit = deliv.recordDeliverable(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "issue", issue.id(), "code_change", Scenario.ref('a'), Scenario.REASON,
                "repo/e2e", "issue sum", "chk-1", "passed", null, false));

        deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "spec", spec.id(), "document", Scenario.ref('b'), Scenario.REASON,
                "repo/e2e", "spec sum", "chk-2", "failed", null, false)));
        RecordDeliverableResult specEdit = deliv.recordDeliverable(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "spec", spec.id(), "document", Scenario.ref('b'), Scenario.REASON,
                "repo/e2e", "spec sum", "chk-2", "passed", null, false));

        deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "task", task.id(), "code_change", Scenario.ref('c'), Scenario.REASON,
                "repo/e2e", "task sum", "chk-3", "failed", null, false)));
        RecordDeliverableResult taskEdit = deliv.recordDeliverable(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "task", task.id(), "code_change", Scenario.ref('c'), Scenario.REASON,
                "repo/e2e", "task sum", "chk-3", "passed", null, false));

        for (long editId : List.of(issueEdit.historyId(), specEdit.historyId(), taskEdit.historyId())) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), editId, Scenario.REASON))
                    .corrects()).isEqualTo(editId);
        }

        // before_data with unknown targetEntity falls through to changes, then entityId
        String badSnap = json.write(new Snapshot.DeliverableRow(1L, "UNKNOWN_TARGET", "x", "code_change", "ref",
                null, "sum", null, null, null, null, Scenario.AUTHOR, Instant.parse("2026-11-05T10:00:00Z"),
                "MANUAL")).text();
        long snapFallthrough = insertHistory(s, "DELIVERABLE", "task:" + task.id() + "@ref", "EDIT", null,
                "{}", badSnap, null);
        assertThat(correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), snapFallthrough, Scenario.REASON)).corrects())
                .isEqualTo(snapFallthrough);

        // changes with unknown target_entity, missing target_id, and missing target_entity fall through to entityId
        String unknownKindChanges = json.write(ChangeSet.empty().with("target_entity", null, "unknown")
                .with("target_id", null, issue.id())).text();
        String onlyEntityChanges = json.write(ChangeSet.empty().with("target_entity", null, "issue")).text();
        String onlyIdChanges = json.write(ChangeSet.empty().with("target_id", null, issue.id())).text();

        long hUnknownKind = insertHistory(s, "DELIVERABLE", "issue:" + issue.id(), "CREATE", null,
                unknownKindChanges, null, null);
        long hOnlyEntity = insertHistory(s, "DELIVERABLE", "spec:" + spec.id(), "CREATE", null,
                onlyEntityChanges, null, null);
        long hOnlyId = insertHistory(s, "DELIVERABLE", "task:" + task.id(), "CREATE", null,
                onlyIdChanges, null, null);
        long hPlainNoAt = insertHistory(s, "DELIVERABLE", issue.id(), "CREATE", null, "{}", null, null);
        long hUnknownPrefix = insertHistory(s, "DELIVERABLE", "bogus:" + issue.id() + "@ref", "CREATE", null,
                "{}", null, null);
        long hLeadingColon = insertHistory(s, "DELIVERABLE", ":" + issue.id(), "CREATE", null, "{}", null, null);

        for (long okId : List.of(hUnknownKind, hOnlyEntity, hOnlyId, hPlainNoAt)) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), okId, Scenario.REASON))
                    .corrects()).isEqualTo(okId);
        }
        // Unknown prefix and leading colon fall back to addIssue(left), which fails IssueId validation cleanly
        Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), hUnknownPrefix, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), hLeadingColon, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("Merged issue changes edge cases, malformed single-entity IDs, and self-referencing correction chains")
    void mergedIssueChangesMalformedIdsAndOriginChains(Scenario s) {
        SaveResult issue = s.newIssue("cor-chain-issue");
        CorrectService correct = s.bean(CorrectService.class);
        LedgerJson json = s.bean(LedgerJson.class);

        // TRANSITION to non-MERGED, TRANSITION to MERGED with empty/blank/malformed merged_into
        long nonMergedTrans = insertHistory(s, "ISSUE", issue.id(), "TRANSITION", "DISPUTED", "{}", null, null);
        long mergedEmptyChanges = insertHistory(s, "ISSUE", issue.id(), "TRANSITION", "MERGED", "{}", null, null);
        long mergedBlankTarget = insertHistory(s, "ISSUE", issue.id(), "TRANSITION", "MERGED",
                json.write(ChangeSet.empty().with("merged_into", null, "   ")).text(), null, null);
        long mergedBadTarget = insertHistory(s, "ISSUE", issue.id(), "TRANSITION", "MERGED",
                json.write(ChangeSet.empty().with("merged_into", null, "bad-issue-id")).text(), null, null);

        for (long id : List.of(nonMergedTrans, mergedEmptyChanges, mergedBlankTarget, mergedBadTarget)) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), id, Scenario.REASON))
                    .corrects()).isEqualTo(id);
        }

        // Self-referencing CORRECT row (cycle guard in originRow, satisfies ck_history_correct & fk_history_corrects)
        long selfId = s.bean(IdAllocator.class).next(Counter.HISTORY);
        s.ctx().jdbc().sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, op,
                                     changes, reason, corrects_id, operation_key)
                VALUES (?, CURRENT_TIMESTAMP, ?, 'ledger_author', 'DECLARED', 'ISSUE', ?, 'CORRECT',
                        '{}', 'cycle test row', ?, ?)
                """)
                .param(selfId)
                .param(Scenario.AUTHOR)
                .param(issue.id())
                .param(selfId)
                .param(Scenario.uuid())
                .update();
        assertThat(correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), selfId, Scenario.REASON)).corrects()).isEqualTo(selfId);

        // Malformed single-entity history rows hit addIssue/addSpec/addTask/addCriterion parse failure
        long badIssue = insertHistory(s, "ISSUE", "bad-id", "CREATE", null, "{}", null, null);
        long badSpec = insertHistory(s, "SPEC", "bad spec", "CREATE", null, "{}", null, null);
        long badTask = insertHistory(s, "TASK", "bad task", "CREATE", null, "{}", null, null);
        long badCrit = insertHistory(s, "CRITERION", "bad crit", "CREATE", null, "{}", null, null);
        long badCase = insertHistory(s, "ISSUE_CASE", "bad-id|1", "CREATE", null, "{}", null, null);

        for (long badId : List.of(badIssue, badSpec, badTask, badCrit, badCase)) {
            Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                    new CorrectCommand(Scenario.uuid(), badId, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        }

        // BatchService invokes prepare() execute lambda on a malformed history row (Resolution.Unresolved inside execute)
        Expect.failure(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Correct(badIssue, Scenario.REASON, null))), ValidationCode.VALIDATION_FAILED);
    }

    @Test
    @DisplayName("SPEC_TASK and CRITERION_LINK multi-pipe splits, active links, before_data, and fallback target kinds")
    void specTaskAndCriterionLinkMultiPipeAndFallbackBranches(Scenario s) {
        SaveResult issue = s.newIssue("cl-issue");
        SaveResult spec = s.newSpec("cl-spec");
        SaveResult task = s.newTask("cl-task");
        SaveResult crit = s.newCriterion("cl-1", "M1", "C1");

        // Create two pairs of specs/tasks that share ambiguous multi-pipe split combinations
        String ambPrefix = s.code() + ":AMB";
        String ambSuffix = s.code() + ":T";
        SaveService save = s.bean(SaveService.class);
        save.save(Scenario.AUTHOR, s.create("spec", ambPrefix, s.specFields("amb-1")));
        save.save(Scenario.AUTHOR, s.create("spec", ambPrefix + "|X", s.specFields("amb-2")));
        save.save(Scenario.AUTHOR, s.create("task", "X|" + ambSuffix, s.taskFields("t-1")));
        save.save(Scenario.AUTHOR, s.create("task", ambSuffix, s.taskFields("t-2")));

        CorrectService correct = s.bean(CorrectService.class);
        LinkService links = s.bean(LinkService.class);
        LedgerJson json = s.bean(LedgerJson.class);

        // SPEC_TASK with leading/trailing empty segments and ambiguous double-match (hits matchedSpec != null branch)
        long stLeadingPipe = insertHistory(s, "SPEC_TASK", "|" + task.id(), "LINK", null, "{}", null, null);
        long stTrailingPipe = insertHistory(s, "SPEC_TASK", spec.id() + "|", "LINK", null, "{}", null, null);
        long stOnlySpecExists = insertHistory(s, "SPEC_TASK", spec.id() + "|MISSING-T", "LINK", null, "{}", null, null);
        long stAmbiguousUnlinked = insertHistory(s, "SPEC_TASK", ambPrefix + "|X|" + ambSuffix, "LINK", null, "{}",
                null, null);
        long stLeadingValidSecond = insertHistory(s, "SPEC_TASK", "|" + spec.id() + "|" + task.id(), "LINK", null,
                "{}", null, null);

        Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), stLeadingPipe, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), stTrailingPipe, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), stOnlySpecExists, Scenario.REASON)), LookupCode.NOT_FOUND);
        assertThat(correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), stAmbiguousUnlinked, Scenario.REASON)).corrects())
                .isEqualTo(stAmbiguousUnlinked);
        Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), stLeadingValidSecond, Scenario.REASON)), LookupCode.NOT_FOUND);

        // CRITERION_LINK before_data where all target IDs are null resolves criterion alone
        String critOnlySnap = json.write(new Snapshot.CriterionLinkRow("k", crit.id(), null, null, null,
                Scenario.AUTHOR)).text();
        long clSnapNoTarget = insertHistory(s, "CRITERION_LINK", crit.id() + "|none", "UNLINK", null, "{}",
                critOnlySnap, null);
        assertThat(correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), clSnapNoTarget, Scenario.REASON)).corrects())
                .isEqualTo(clSnapNoTarget);

        // Link all three targets to crit simultaneously so first-pass active-link loop iterates across all three branches
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_task", crit.id(), task.id(),
                Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_issue", crit.id(), issue.id(),
                Scenario.REASON, false));
        links.link(Scenario.AUTHOR, new LinkCommand(Scenario.uuid(), "criterion_spec", crit.id(), spec.id(),
                Scenario.REASON, false));

        // UNLINK changes (before set, after null) for each kind + unknown kind token
        String unlinkTaskChanges = json.write(ChangeSet.empty().with("kind", "criterion_task", null)).text();
        String unlinkIssueChanges = json.write(ChangeSet.empty().with("kind", "criterion_issue", null)).text();
        String unlinkSpecChanges = json.write(ChangeSet.empty().with("kind", "criterion_spec", null)).text();
        String unknownKindChanges = json.write(ChangeSet.empty().with("kind", null, "criterion_other")).text();

        long clActiveTask = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + task.id(), "UNLINK", null,
                unlinkTaskChanges, null, null);
        long clActiveIssue = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + issue.id(), "UNLINK", null,
                unlinkIssueChanges, null, null);
        long clActiveSpec = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + spec.id(), "UNLINK", null,
                unlinkSpecChanges, null, null);
        long clActiveUnknownKind = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + spec.id(), "LINK", null,
                unknownKindChanges, null, null);

        for (long id : List.of(clActiveTask, clActiveIssue, clActiveSpec, clActiveUnknownKind)) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), id, Scenario.REASON))
                    .corrects()).isEqualTo(id);
        }

        // Fallback target branches: typed missing target (ISSUE, SPEC, TASK), multi-pipe with existing crits, and ANY with missing crit
        save.save(Scenario.AUTHOR, s.create("criterion", crit.id() + "|MID", s.criterionFields("M1", "C1-MID")));
        long clFallbackIssue = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + s.issueId(99), "UNLINK", null,
                unlinkIssueChanges, null, null);
        long clFallbackSpec = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + s.specId(99), "UNLINK", null,
                unlinkSpecChanges, null, null);
        long clFallbackTask = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + s.taskId(99), "UNLINK", null,
                unlinkTaskChanges, null, null);
        long clLeadingPipe = insertHistory(s, "CRITERION_LINK", "|" + task.id(), "LINK", null, "{}", null, null);
        long clMultiPipeMissingTargets = insertHistory(s, "CRITERION_LINK", crit.id() + "|MID|END", "LINK", null,
                "{}", null, null);
        long clMissingCritExistingIssue = insertHistory(s, "CRITERION_LINK", "MISSING-C|" + issue.id(), "LINK", null,
                "{}", null, null);
        long clMissingCritExistingSpec = insertHistory(s, "CRITERION_LINK", "MISSING-C|" + spec.id(), "LINK", null,
                "{}", null, null);
        long clMissingCritExistingTask = insertHistory(s, "CRITERION_LINK", "MISSING-C|" + task.id(), "LINK", null,
                "{}", null, null);
        long clMissingBothMultiPipe = insertHistory(s, "CRITERION_LINK", "MISSING-1|MISSING-2|MISSING-3", "LINK", null,
                "{}", null, null);

        Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), clLeadingPipe, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);

        for (long notFoundId : List.of(clFallbackIssue, clFallbackSpec, clFallbackTask, clMultiPipeMissingTargets,
                clMissingCritExistingIssue, clMissingCritExistingSpec, clMissingCritExistingTask,
                clMissingBothMultiPipe)) {
            Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                    new CorrectCommand(Scenario.uuid(), notFoundId, Scenario.REASON)), LookupCode.NOT_FOUND);
        }

        // Verify referencedEndpoints for missing-criterion ANY rows includes both criterion and resolved existing target
        CorrectOperation op = s.bean(CorrectOperation.class);
        assertThat(op.referencedEndpoints(clMissingCritExistingIssue)).hasSize(2);
        assertThat(op.referencedEndpoints(clMissingCritExistingSpec)).hasSize(2);
        assertThat(op.referencedEndpoints(clMissingCritExistingTask)).hasSize(2);
    }
}
