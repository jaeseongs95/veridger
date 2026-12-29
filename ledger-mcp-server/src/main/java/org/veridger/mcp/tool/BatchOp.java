// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.MilestoneService.Move;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchOpInput.MilestoneItems;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.LinkKind;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestLinkAction;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.PurposeAction;
import org.veridger.domain.rule.TestTagAction;
import org.veridger.domain.rule.VerificationVerdict;

/**
 * One operation inside {@code ledger_batch} on the wire: {@code op} selects the variant, and the whole batch shares a
 * single top-level {@code operationKey} (any {@code operationKey} inside an operation is rejected as an unknown key).
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "op")
@JsonSubTypes({
    @JsonSubTypes.Type(value = BatchOp.Save.class, name = "save"),
    @JsonSubTypes.Type(value = BatchOp.Transition.class, name = "transition"),
    @JsonSubTypes.Type(value = BatchOp.RecordDeliverable.class, name = "record_deliverable"),
    @JsonSubTypes.Type(value = BatchOp.RecordCase.class, name = "record_case"),
    @JsonSubTypes.Type(value = BatchOp.Link.class, name = "link"),
    @JsonSubTypes.Type(value = BatchOp.Correct.class, name = "correct"),
    @JsonSubTypes.Type(value = BatchOp.Milestone.class, name = "milestone"),
    @JsonSubTypes.Type(value = BatchOp.RecordVerification.class, name = "record_verification"),
    @JsonSubTypes.Type(value = BatchOp.TestLink.class, name = "test_link"),
    @JsonSubTypes.Type(value = BatchOp.TestTag.class, name = "test_tag"),
    @JsonSubTypes.Type(value = BatchOp.Purpose.class, name = "purpose"),
    @JsonSubTypes.Type(value = BatchOp.TestCaseSave.class, name = "test_case_save")
})
public sealed interface BatchOp {

    BatchOpInput toInput(@Nullable String defaultReason);

    /** The operations of a {@code ledger_batch} call as the application takes them; a missing entry stays missing. */
    static List<@Nullable BatchOpInput> inputs(List<@Nullable BatchOp> ops, @Nullable String defaultReason) {
        return ops.stream().map(op -> op == null ? null : op.toInput(defaultReason)).toList();
    }

    @Nullable String reason();

    default @Nullable String reasonOr(@Nullable String defaultReason) {
        String r = reason();
        return r == null ? defaultReason : r;
    }

    record Save(
            @JsonProperty("entity") @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK"}) String entity,
            @JsonProperty("fields") @Nullable SaveFields fields,
            @JsonProperty("reason") @Nullable String reason, @JsonProperty("id") @Nullable String id,
            @JsonProperty("expected_version") @Nullable Long expectedVersion,
            @JsonProperty("milestone") @Nullable String milestone,
            @JsonProperty("milestone_id") @Nullable String milestoneId) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.Save(entity, fields == null ? null : fields.toInput(), reasonOr(defaultReason), id,
                    expectedVersion, milestone, milestoneId);
        }
    }

    record Transition(
            @JsonProperty("entity") @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK"}) String entity,
            @JsonProperty("id") String id, @JsonProperty("expected_version") Long expectedVersion,
            @JsonProperty("to") @Choice(from = {IssueStatus.class, SpecStatus.class, TaskState.class},
                    verification = Choice.Verification.EXCLUDED) String to,
            @JsonProperty("reason") @Nullable String reason, @JsonProperty("evidence_uri") @Nullable String evidenceUri,
            @JsonProperty("evidence_sha256") @Nullable String evidenceSha256,
            @JsonProperty("merged_into") @Nullable String mergedInto,
            @JsonProperty("attachment_id") @Nullable String attachmentId,
            @JsonProperty("tests_waived_reason") @Nullable String testsWaivedReason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.Transition(entity, id, expectedVersion, to, reasonOr(defaultReason), evidenceUri,
                    evidenceSha256, mergedInto, attachmentId, testsWaivedReason);
        }
    }

    record RecordDeliverable(@JsonProperty("target_entity") @Choice(from = DeliverableTarget.class) String targetEntity,
            @JsonProperty("target_id") String targetId,
            @JsonProperty("kind") @CommonCode(group = CodeGroup.DELIVERABLE_KIND) String kind,
            @JsonProperty("deliverable_ref") String deliverableRef, @JsonProperty("reason") @Nullable String reason,
            @JsonProperty("location") @Nullable String location, @JsonProperty("summary") String summary,
            @JsonProperty("check_ref") @Nullable String checkRef,
            @JsonProperty("check_result") @Choice(from = CheckResult.class) @Nullable String checkResult,
            @JsonProperty("checked_at") @Nullable String checkedAt, @JsonProperty("mark_done") @Nullable Boolean markDone,
            @JsonProperty("attachment_id") @Nullable String attachmentId,
            @JsonProperty("tests_waived_reason") @Nullable String testsWaivedReason,
            @JsonProperty("expected_version") @Nullable Long expectedVersion) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.RecordDeliverable(targetEntity, targetId, kind, deliverableRef,
                    reasonOr(defaultReason), location, summary, checkRef, checkResult, checkedAt, markDone, attachmentId,
                    testsWaivedReason, expectedVersion);
        }
    }

    /** {@code ledger_record_verification} inside a batch. */
    record RecordVerification(@JsonProperty("project_id") String projectId,
            @JsonProperty("targets") List<VerificationTarget> targets,
            @JsonProperty("method_summary") String methodSummary,
            @JsonProperty("items") List<VerificationItem> items,
            @JsonProperty("result") @Choice(from = VerificationVerdict.class) String result,
            @JsonProperty("reason") @Nullable String reason, @JsonProperty("performed_at") @Nullable String performedAt,
            @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("attachment_ids") @Nullable List<String> attachmentIds) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.RecordVerification(projectId, VerificationTarget.inputs(targets), methodSummary,
                    VerificationItem.inputs(items), result, reasonOr(defaultReason), performedAt, environment,
                    attachmentIds);
        }
    }

    /** A link of a record to the test cases that check it, added, taken away or carried. */
    record TestLink(@JsonProperty("project_id") String projectId,
            @JsonProperty("entity") @Choice(from = HistoryEntity.class,
                    only = {"ISSUE", "TASK", "SPEC", "ISSUE_CASE", "ADR", "RULE", "PURPOSE"}, readByTheTool = true) String entity,
            @JsonProperty("id") String id,
            @JsonProperty("action") @Choice(from = TestLinkAction.class, readByTheTool = true) String action,
            @JsonProperty("milestone_id") @Nullable String milestoneId, @JsonProperty("milestone") @Nullable String milestone,
            @JsonProperty("mode") @Choice(from = TestSelectorMode.class, readByTheTool = true) @Nullable String mode,
            @JsonProperty("kind") @Choice(from = TestPatternKind.class, readByTheTool = true) @Nullable String kind,
            @JsonProperty("pattern") @Nullable String pattern, @JsonProperty("item") @Nullable Integer item,
            @JsonProperty("link_no") @Nullable Integer linkNo, @JsonProperty("reason") @Nullable String reason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.TestLink(projectId, entity, id, action, milestoneId, milestone, mode, kind, pattern,
                    item, linkNo, reasonOr(defaultReason));
        }
    }

    /**
     * A purpose of a project proposed ({@code propose} without {@code id}), a new text proposed for a confirmed one ({@code propose}
     * with {@code id}) or its retirement proposed ({@code propose_retire}); the owner confirms in the admin web.
     */
    record Purpose(@JsonProperty("project_id") String projectId,
            @JsonProperty("action") @Choice(from = PurposeAction.class, only = {"PROPOSE", "PROPOSE_RETIRE"}, readByTheTool = true) String action,
            @JsonProperty("id") @Nullable String id, @JsonProperty("purpose_text") @Nullable String purposeText,
            @JsonProperty("expected_version") @Nullable Long expectedVersion,
            @JsonProperty("reason") @Nullable String reason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.Purpose(projectId, action, id, purposeText, expectedVersion, reasonOr(defaultReason));
        }
    }

    /** A tag of the test cases of a project made, renamed, retired or brought back. */
    record TestTag(@JsonProperty("project_id") String projectId,
            @JsonProperty("action") @Choice(from = TestTagAction.class, readByTheTool = true) String action,
            @JsonProperty("code") String code, @JsonProperty("name") @Nullable String name,
            @JsonProperty("expected_version") @Nullable Long expectedVersion,
            @JsonProperty("reason") @Nullable String reason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.TestTag(projectId, action, code, name, expectedVersion, reasonOr(defaultReason));
        }
    }

    /** A single test case created or updated inside a batch ({@code ledger_test_case_save}). */
    record TestCaseSave(@JsonProperty("project_id") String projectId,
            @JsonProperty("id") @Nullable String id, @JsonProperty("expected_version") @Nullable Long expectedVersion,
            @JsonProperty("kind") @CommonCode(group = CodeGroup.TEST_CASE_KIND) String kind, @JsonProperty("title") String title,
            @JsonProperty("summary") @Nullable String summary, @JsonProperty("purpose") String purpose,
            @JsonProperty("preconditions") @Nullable String preconditions,
            @JsonProperty("inputs") @Nullable String inputs, @JsonProperty("steps") @Nullable String steps,
            @JsonProperty("expected_result") @Nullable String expectedResult,
            @JsonProperty("postconditions") @Nullable String postconditions,
            @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("priority") @Choice(fixed = "", from = org.veridger.domain.rule.TestCasePriority.class) String priority,
            @JsonProperty("tags") @Nullable List<String> tags,
            @JsonProperty("state") @Choice(from = org.veridger.domain.rule.TestCaseState.class) @Nullable String state,
            @JsonProperty("milestone_ids") @Nullable List<String> milestoneIds,
            @JsonProperty("milestones") @Nullable List<String> milestones,
            @JsonProperty("reason") @Nullable String reason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.TestCaseSave(projectId, id, expectedVersion, kind, title, summary, purpose, preconditions,
                    inputs, steps, expectedResult, postconditions, environment, priority, tags, state, milestoneIds,
                    milestones, reasonOr(defaultReason));
        }
    }

    record RecordCase(@JsonProperty("issue_id") String issueId, @JsonProperty("observation") String observation,
            @JsonProperty("reason") @Nullable String reason, @JsonProperty("evidence") @Nullable String evidence,
            @JsonProperty("source_quote") @Nullable String sourceQuote, @JsonProperty("observed_at") @Nullable String observedAt,
            @JsonProperty("attachment_id") @Nullable String attachmentId) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.RecordCase(issueId, observation, reasonOr(defaultReason), evidence, sourceQuote,
                    observedAt, attachmentId);
        }
    }

    record Link(@JsonProperty("kind")
            @CommonCode(group = CodeGroup.RELATION_KIND, from = LinkKind.class, except = "RELATION") String kind,
            @JsonProperty("a") String a, @JsonProperty("b") String b,
            @JsonProperty("reason") @Nullable String reason, @JsonProperty("remove") @Nullable Boolean remove)
            implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.Link(kind, a, b, reasonOr(defaultReason), remove);
        }
    }

    record Correct(@JsonProperty("history_id") Long historyId, @JsonProperty("reason") @Nullable String reason,
            @JsonProperty("attachment_id") @Nullable String attachmentId) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.Correct(historyId, reasonOr(defaultReason), attachmentId);
        }
    }

    record Milestone(@JsonProperty("project_id") String projectId, @JsonProperty("name") @Nullable String name,
            @JsonProperty("reason") @Nullable String reason, @JsonProperty("create") @Nullable Boolean create,
            @JsonProperty("milestone_id") @Nullable String milestoneId,
            @JsonProperty("description") @Nullable String description,
            @JsonProperty("link_items") @Nullable MilestoneItems linkItems,
            @JsonProperty("unlink_items") @Nullable MilestoneItems unlinkItems,
            @JsonProperty("move_before_id") @Nullable String moveBeforeId,
            @JsonProperty("move_after_id") @Nullable String moveAfterId,
            @JsonProperty("move_to") @Choice(from = {}, fixed = {Move.FIRST, Move.LAST}) @Nullable String moveTo,
            @JsonProperty("expected_version") @Nullable Long expectedVersion) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.Milestone(projectId, name, reasonOr(defaultReason), create, milestoneId,
                    description, linkItems, unlinkItems, moveBeforeId, moveAfterId, moveTo, expectedVersion);
        }
    }
}
