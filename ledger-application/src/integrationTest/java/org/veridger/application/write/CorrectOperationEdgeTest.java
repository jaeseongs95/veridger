// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.EntityId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Edge tests for {@link CorrectOperation} covering endpoint discovery, deliverable snapshots and changes, composite keys
 * read by {@code HistoryKey} (with and without owner_key, refused when two readings remain), merged-issue changes, and
 * correction chains.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class CorrectOperationEdgeTest {

    private static long insertHistory(Scenario s, String entity, String entityId, String op, @Nullable String toState,
            String changesJson, @Nullable String beforeJson) {
        return insertHistory(s, entity, entityId, null, op, toState, changesJson, beforeJson);
    }

    /** A history row as an older write stored it; {@code ownerKey} null is a row written before owner_key existed. */
    private static long insertHistory(Scenario s, String entity, String entityId, @Nullable String ownerKey, String op,
            @Nullable String toState, String changesJson, @Nullable String beforeJson) {
        long nextId = s.ctx().tx(() -> s.bean(IdAllocator.class).next(Counter.HISTORY));
        s.ctx().jdbc().sql("""
                INSERT INTO history (id, occurred_at, author_id, login, actor_assurance, entity, entity_id, owner_key, op,
                                     to_state, changes, before_data, reason, corrects_id, operation_key)
                VALUES (?, CURRENT_TIMESTAMP, ?, 'ledger_author', 'DECLARED', ?, ?, ?, ?, ?, ?, ?,
                        'legacy test history row', NULL, ?)
                """)
                .param(nextId)
                .param(Scenario.AUTHOR)
                .param(entity)
                .param(entityId)
                .param(ownerKey)
                .param(op)
                .param(toState)
                .param(changesJson)
                .param(beforeJson)
                .param(Scenario.uuid())
                .update();
        return nextId;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8899")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8900")
    @Test
    @DisplayName("Deliverable corrections resolve via before_data snapshot, changes, and the key, and refuse a key not in the form")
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
        RecordDeliverableResult issueEdit = deliv.recordDeliverable(Scenario.AUTHOR, s.justRead(new RecordDeliverableCommand(
                Scenario.uuid(), "issue", issue.id(), "code_change", Scenario.ref('a'), Scenario.REASON,
                "repo/e2e", "issue sum", "chk-1", "passed", null, false)));

        deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "spec", spec.id(), "document", Scenario.ref('b'), Scenario.REASON,
                "repo/e2e", "spec sum", "chk-2", "failed", null, false)));
        RecordDeliverableResult specEdit = deliv.recordDeliverable(Scenario.AUTHOR, s.justRead(new RecordDeliverableCommand(
                Scenario.uuid(), "spec", spec.id(), "document", Scenario.ref('b'), Scenario.REASON,
                "repo/e2e", "spec sum", "chk-2", "passed", null, false)));

        deliv.recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(
                Scenario.uuid(), "task", task.id(), "code_change", Scenario.ref('c'), Scenario.REASON,
                "repo/e2e", "task sum", "chk-3", "failed", null, false)));
        RecordDeliverableResult taskEdit = deliv.recordDeliverable(Scenario.AUTHOR, s.justRead(new RecordDeliverableCommand(
                Scenario.uuid(), "task", task.id(), "code_change", Scenario.ref('c'), Scenario.REASON,
                "repo/e2e", "task sum", "chk-3", "passed", null, false)));

        for (long editId : List.of(issueEdit.historyId(), specEdit.historyId(), taskEdit.historyId())) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), editId, Scenario.REASON))
                    .corrects()).isEqualTo(editId);
        }

        // before_data with unknown targetEntity falls through to changes, then entityId
        String badSnap = json.write(new Snapshot.DeliverableRow(1L, "UNKNOWN_TARGET", "x", "code_change", "ref",
                null, "sum", null, null, null, null, Scenario.AUTHOR, Instant.parse("2026-11-05T10:00:00Z"),
                "MANUAL")).text();
        long snapFallthrough = insertHistory(s, "DELIVERABLE", "task:" + task.id() + "@code_change:ref", "EDIT", null,
                "{}", badSnap);
        assertThat(correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), snapFallthrough, Scenario.REASON)).corrects())
                .isEqualTo(snapFallthrough);

        // changes with unknown target_entity, missing target_id, and missing target_entity fall through to the key
        String unknownKindChanges = json.write(ChangeSet.empty().with("target_entity", null, "unknown")
                .with("target_id", null, issue.id())).text();
        String onlyEntityChanges = json.write(ChangeSet.empty().with("target_entity", null, "issue")).text();
        String onlyIdChanges = json.write(ChangeSet.empty().with("target_id", null, issue.id())).text();

        long hUnknownKind = insertHistory(s, "DELIVERABLE", "issue:" + issue.id() + "@code_change:r", "CREATE", null,
                unknownKindChanges, null);
        long hOnlyEntity = insertHistory(s, "DELIVERABLE", "spec:" + spec.id() + "@document:r", "CREATE", null,
                onlyEntityChanges, null);
        long hOnlyId = insertHistory(s, "DELIVERABLE", "task:" + task.id() + "@code_change:r", "CREATE", null,
                onlyIdChanges, null);
        long hLegacyIssue = insertHistory(s, "DELIVERABLE", issue.id() + "@abc", "CREATE", null, "{}", null);

        for (long okId : List.of(hUnknownKind, hOnlyEntity, hOnlyId, hLegacyIssue)) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), okId, Scenario.REASON))
                    .corrects()).isEqualTo(okId);
        }
        // a key that no write has the form of is refused: it is never taken for the key of an issue
        long hPlainNoAt = insertHistory(s, "DELIVERABLE", issue.id(), "CREATE", null, "{}", null);
        long hUnknownPrefix = insertHistory(s, "DELIVERABLE", "bogus:" + issue.id() + "@code_change:r", "CREATE", null,
                "{}", null);
        long hLeadingColon = insertHistory(s, "DELIVERABLE", ":" + issue.id(), "CREATE", null, "{}", null);
        long hNoKind = insertHistory(s, "DELIVERABLE", "task:" + task.id() + "@ref", "CREATE", null, "{}", null);
        for (long badId : List.of(hPlainNoAt, hUnknownPrefix, hLeadingColon, hNoKind)) {
            assertKeyUnreadable(correct, badId);
        }
    }

    private static CorrectCommand correction(long historyId) {
        return new CorrectCommand(Scenario.uuid(), historyId, Scenario.REASON);
    }

    private static void assertKeyUnreadable(CorrectService correct, long historyId) {
        LedgerException refusal = Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), historyId, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refusal).reason()).isEqualTo(ValidationReason.HISTORY_KEY_UNREADABLE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8901")
    @Test
    @DisplayName("Merged issue changes edge cases, malformed single-entity IDs, and self-referencing correction chains")
    void mergedIssueChangesMalformedIdsAndOriginChains(Scenario s) {
        SaveResult issue = s.newIssue("cor-chain-issue");
        CorrectService correct = s.bean(CorrectService.class);
        LedgerJson json = s.bean(LedgerJson.class);

        // TRANSITION to non-MERGED, TRANSITION to MERGED with empty/blank/malformed merged_into
        long nonMergedTrans = insertHistory(s, "ISSUE", issue.id(), "TRANSITION", "DISPUTED", "{}", null);
        long mergedEmptyChanges = insertHistory(s, "ISSUE", issue.id(), "TRANSITION", "MERGED", "{}", null);
        long mergedBlankTarget = insertHistory(s, "ISSUE", issue.id(), "TRANSITION", "MERGED",
                json.write(ChangeSet.empty().with("merged_into", null, "   ")).text(), null);
        long mergedBadTarget = insertHistory(s, "ISSUE", issue.id(), "TRANSITION", "MERGED",
                json.write(ChangeSet.empty().with("merged_into", null, "bad-issue-id")).text(), null);

        for (long id : List.of(nonMergedTrans, mergedEmptyChanges, mergedBlankTarget, mergedBadTarget)) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), id, Scenario.REASON))
                    .corrects()).isEqualTo(id);
        }

        // Self-referencing CORRECT row (cycle guard in originRow, satisfies fk_history_corrects)
        long selfId = s.ctx().tx(() -> s.bean(IdAllocator.class).next(Counter.HISTORY));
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
        long badIssue = insertHistory(s, "ISSUE", "bad-id", "CREATE", null, "{}", null);
        long badSpec = insertHistory(s, "SPEC", "bad spec", "CREATE", null, "{}", null);
        long badTask = insertHistory(s, "TASK", "bad task", "CREATE", null, "{}", null);
        long badCrit = insertHistory(s, "CRITERION", "bad crit", "CREATE", null, "{}", null);
        long badCase = insertHistory(s, "ISSUE_CASE", "bad-id|1", "CREATE", null, "{}", null);
        // an issue case row whose owner_key is not the start of its key is refused, not read past the owner
        long caseOwnerDiffers = insertHistory(s, "ISSUE_CASE", issue.id() + "|1", s.issueId(9999), "CREATE", null,
                "{}", null);

        String longest = String.valueOf(EntityId.MAX_LENGTH);
        Expect.refused(() -> correct.correct(Scenario.AUTHOR, correction(badIssue)), "issue_id",
                ValidationReason.ISSUE_ID_FORMAT);
        Expect.refused(() -> correct.correct(Scenario.AUTHOR, correction(badSpec)), "spec_id",
                ValidationReason.MUST_BE_ID, longest);
        Expect.refused(() -> correct.correct(Scenario.AUTHOR, correction(badTask)), "task_id",
                ValidationReason.MUST_BE_ID, longest);
        Expect.refused(() -> correct.correct(Scenario.AUTHOR, correction(badCrit)), "criterion_id",
                ValidationReason.MUST_BE_ID, longest);
        for (long badKey : List.of(badCase, caseOwnerDiffers)) {
            Expect.refused(() -> correct.correct(Scenario.AUTHOR, correction(badKey)), "history_id",
                    ValidationReason.HISTORY_KEY_UNREADABLE, "issue_case");
        }

        // BatchService invokes prepare() execute lambda on a malformed history row
        Expect.refused(() -> s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Correct(badIssue, Scenario.REASON, null))), "issue_id",
                ValidationReason.ISSUE_ID_FORMAT);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10035")
    @Test
    @DisplayName("SPEC_TASK and CRITERION_LINK keys are read from owner_key or a single |, refused otherwise, never probed")
    void specTaskAndCriterionLinkKeysAreReadOrRefused(Scenario s) {
        SaveResult issue = s.newIssue("cl-issue");
        SaveResult spec = s.newSpec("cl-spec");
        SaveResult task = s.newTask("cl-task");
        SaveResult crit = s.newCriterion("cl-1", "M1", "C1");

        // Two spec/task pairs whose ids hold | so that both share the key <ambPrefix>|X|<ambSuffix>
        String ambPrefix = s.code() + ":AMB";
        String ambSuffix = s.code() + ":T";
        SaveService save = s.bean(SaveService.class);
        save.save(Scenario.AUTHOR, s.create("spec", ambPrefix, s.specFields("amb-1")));
        save.save(Scenario.AUTHOR, s.create("spec", ambPrefix + "|X", s.specFields("amb-2")));
        save.save(Scenario.AUTHOR, s.create("task", "X|" + ambSuffix, s.taskFields("t-1")));
        save.save(Scenario.AUTHOR, s.create("task", ambSuffix, s.taskFields("t-2")));

        CorrectService correct = s.bean(CorrectService.class);
        CorrectOperation op = s.bean(CorrectOperation.class);
        LedgerJson json = s.bean(LedgerJson.class);
        String ambiguousKey = ambPrefix + "|X|" + ambSuffix;

        // SPEC_TASK without owner_key: an empty side is malformed, a single | is read, two | are refused
        long stLeadingPipe = insertHistory(s, "SPEC_TASK", "|" + task.id(), "LINK", null, "{}", null);
        long stTrailingPipe = insertHistory(s, "SPEC_TASK", spec.id() + "|", "LINK", null, "{}", null);
        long stOnlySpecExists = insertHistory(s, "SPEC_TASK", spec.id() + "|MISSING-T", "LINK", null, "{}", null);
        long stAmbiguous = insertHistory(s, "SPEC_TASK", ambiguousKey, "LINK", null, "{}", null);
        long stLeadingValidSecond = insertHistory(s, "SPEC_TASK", "|" + spec.id() + "|" + task.id(), "LINK", null,
                "{}", null);

        for (long badId : List.of(stLeadingPipe, stTrailingPipe, stAmbiguous, stLeadingValidSecond)) {
            LedgerException refusal = Expect.failure(() -> correct.correct(Scenario.AUTHOR,
                    new CorrectCommand(Scenario.uuid(), badId, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
            assertThat(Expect.firstIssue(refusal).reason()).isEqualTo(ValidationReason.HISTORY_KEY_UNREADABLE);
            assertThat(op.referencedEndpoints(badId)).as("no endpoint is guessed").isEmpty();
        }
        Expect.fails(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), stOnlySpecExists, Scenario.REASON)), LookupCode.NOT_FOUND);

        // SPEC_TASK with owner_key: the same ambiguous key names exactly the pair whose spec is the owner
        long stOwnedLong = insertHistory(s, "SPEC_TASK", ambiguousKey, ambPrefix + "|X", "LINK", null, "{}", null);
        long stOwnedShort = insertHistory(s, "SPEC_TASK", ambiguousKey, ambPrefix, "LINK", null, "{}", null);
        assertThat(op.referencedEndpoints(stOwnedLong)).containsExactly(
                new CorrectOperation.EndpointRef.SpecRef(SpecId.of(ambPrefix + "|X"), Scope.SPEC_UPDATE),
                new CorrectOperation.EndpointRef.TaskRef(TaskId.of(ambSuffix), Scope.SPEC_UPDATE));
        assertThat(op.referencedEndpoints(stOwnedShort)).containsExactly(
                new CorrectOperation.EndpointRef.SpecRef(SpecId.of(ambPrefix), Scope.SPEC_UPDATE),
                new CorrectOperation.EndpointRef.TaskRef(TaskId.of("X|" + ambSuffix), Scope.SPEC_UPDATE));
        for (long ownedId : List.of(stOwnedLong, stOwnedShort)) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), ownedId, Scenario.REASON))
                    .corrects()).isEqualTo(ownedId);
        }

        // CRITERION_LINK before_data must name exactly one target: one without a target is refused
        String critOnlySnap = json.write(new Snapshot.CriterionLinkRow("k", crit.id(), null, null, null,
                Scenario.AUTHOR)).text();
        long clSnapNoTarget = insertHistory(s, "CRITERION_LINK", crit.id() + "|none", "UNLINK", null, "{}",
                critOnlySnap);
        Expect.refused(() -> correct.correct(Scenario.AUTHOR,
                new CorrectCommand(Scenario.uuid(), clSnapNoTarget, Scenario.REASON)), "history_id",
                ValidationReason.HISTORY_KEY_UNREADABLE, "criterion_link");

        s.link("criterion_task", crit.id(), task.id());
        s.link("criterion_issue", crit.id(), issue.id());
        s.link("criterion_spec", crit.id(), spec.id());

        // the kind of the row (before of an UNLINK, after of a LINK) tells what the target of the key is
        String unlinkTaskChanges = json.write(ChangeSet.empty().with("kind", "criterion_task", null)).text();
        String unlinkIssueChanges = json.write(ChangeSet.empty().with("kind", "criterion_issue", null)).text();
        String unlinkSpecChanges = json.write(ChangeSet.empty().with("kind", "criterion_spec", null)).text();
        String linkIssueChanges = json.write(ChangeSet.empty().with("kind", null, "criterion_issue")).text();
        String unknownKindChanges = json.write(ChangeSet.empty().with("kind", null, "criterion_other")).text();
        String critTaskKey = crit.id() + "|" + task.id();
        String critSpecKey = crit.id() + "|" + spec.id();

        long clTask = insertHistory(s, "CRITERION_LINK", critTaskKey, "UNLINK", null,
                unlinkTaskChanges, null);
        long clIssue = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + issue.id(), "UNLINK", null,
                unlinkIssueChanges, null);
        long clSpec = insertHistory(s, "CRITERION_LINK", critSpecKey, "UNLINK", null,
                unlinkSpecChanges, null);
        for (long id : List.of(clTask, clIssue, clSpec)) {
            assertThat(correct.correct(Scenario.AUTHOR, new CorrectCommand(Scenario.uuid(), id, Scenario.REASON))
                    .corrects()).isEqualTo(id);
        }
        assertThat(op.referencedEndpoints(clSpec)).containsExactly(
                new CorrectOperation.EndpointRef.CriterionRef(CriterionId.of(crit.id()), Scope.CRITERION_UPDATE),
                new CorrectOperation.EndpointRef.SpecRef(SpecId.of(spec.id()), Scope.CRITERION_UPDATE));

        // a row without a criterion kind does not say what its target is: it is refused, whatever rows exist
        long clUnknownKind = insertHistory(s, "CRITERION_LINK", critSpecKey, "LINK", null,
                unknownKindChanges, null);
        long clNoKind = insertHistory(s, "CRITERION_LINK", critTaskKey, "LINK", null, "{}", null);
        long clLeadingPipe = insertHistory(s, "CRITERION_LINK", "|" + task.id(), "LINK", null, linkIssueChanges, null);
        save.save(Scenario.AUTHOR, s.create("criterion", crit.id() + "|MID", s.criterionFields("M1", "C1-MID")));
        long clTwoBarsTask = insertHistory(s, "CRITERION_LINK", crit.id() + "|MID|END", "UNLINK", null,
                unlinkTaskChanges, null);
        for (long badId : List.of(clUnknownKind, clNoKind, clLeadingPipe, clTwoBarsTask)) {
            assertKeyUnreadable(correct, badId);
        }

        // an issue target ends the key at its last | (an issue id holds none), so a criterion id with | reads without owner
        long clPipeCriterionIssue = insertHistory(s, "CRITERION_LINK", crit.id() + "|MID|" + issue.id(), "LINK", null,
                linkIssueChanges, null);
        assertThat(op.referencedEndpoints(clPipeCriterionIssue)).containsExactly(
                new CorrectOperation.EndpointRef.CriterionRef(CriterionId.of(crit.id() + "|MID"), Scope.CRITERION_UPDATE),
                new CorrectOperation.EndpointRef.IssueRef(IssueId.of(issue.id()), Scope.CRITERION_UPDATE));

        // a target or criterion that does not exist is reported as not found, after the key is read
        long clMissingIssue = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + s.issueId(99), "UNLINK", null,
                unlinkIssueChanges, null);
        long clMissingSpec = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + s.specId(99), "UNLINK", null,
                unlinkSpecChanges, null);
        long clMissingTask = insertHistory(s, "CRITERION_LINK", crit.id() + "|" + s.taskId(99), "UNLINK", null,
                unlinkTaskChanges, null);
        long clMissingCriterion = insertHistory(s, "CRITERION_LINK", "MISSING-C|" + issue.id(), "LINK", null,
                linkIssueChanges, null);
        for (long notFoundId : List.of(clMissingIssue, clMissingSpec, clMissingTask, clMissingCriterion)) {
            Expect.fails(() -> correct.correct(Scenario.AUTHOR,
                    new CorrectCommand(Scenario.uuid(), notFoundId, Scenario.REASON)), LookupCode.NOT_FOUND);
        }
        assertThat(op.referencedEndpoints(clMissingCriterion)).containsExactly(
                new CorrectOperation.EndpointRef.CriterionRef(CriterionId.of("MISSING-C"), Scope.CRITERION_UPDATE),
                new CorrectOperation.EndpointRef.IssueRef(IssueId.of(issue.id()), Scope.CRITERION_UPDATE));
    }
}
