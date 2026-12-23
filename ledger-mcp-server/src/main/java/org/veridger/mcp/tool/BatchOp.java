// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchOpInput.MilestoneItems;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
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
    @JsonSubTypes.Type(value = BatchOp.TestScope.class, name = "test_scope"),
    @JsonSubTypes.Type(value = BatchOp.TestWaiver.class, name = "test_waiver"),
    @JsonSubTypes.Type(value = BatchOp.TestTag.class, name = "test_tag"),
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
            @JsonProperty("entity") @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK", "CRITERION"}) String entity,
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
            @JsonProperty("entity") @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK", "CRITERION"}) String entity,
            @JsonProperty("id") String id, @JsonProperty("expected_version") Long expectedVersion,
            @JsonProperty("to") @Choice(from = {IssueStatus.class, SpecStatus.class, TaskState.class, CriterionState.class},
                    verification = Choice.Verification.EXCLUDED) String to,
            @JsonProperty("reason") String reason, @JsonProperty("evidence_uri") String evidenceUri,
            @JsonProperty("evidence_sha256") String evidenceSha256, @JsonProperty("merged_into") String mergedInto,
            @JsonProperty("attachment_id") String attachmentId,
            @JsonProperty("verification_waived_reason") String verificationWaivedReason,
            @JsonProperty("tests_waived_reason") String testsWaivedReason,
            @JsonProperty("rules_waived_reason") String rulesWaivedReason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.Transition(entity, id, expectedVersion, to, reasonOr(defaultReason), evidenceUri,
                    evidenceSha256, mergedInto, attachmentId, verificationWaivedReason, testsWaivedReason,
                    rulesWaivedReason);
        }
    }

    record RecordDeliverable(@JsonProperty("target_entity") @Choice(from = DeliverableTarget.class) String targetEntity,
            @JsonProperty("target_id") String targetId,
            @JsonProperty("kind") @CommonCode(group = CodeGroup.DELIVERABLE_KIND) String kind,
            @JsonProperty("deliverable_ref") String deliverableRef, @JsonProperty("reason") String reason,
            @JsonProperty("location") String location, @JsonProperty("summary") String summary,
            @JsonProperty("check_ref") String checkRef,
            @JsonProperty("check_result") @Choice(from = CheckResult.class) String checkResult,
            @JsonProperty("checked_at") String checkedAt, @JsonProperty("mark_done") Boolean markDone,
            @JsonProperty("attachment_id") String attachmentId,
            @JsonProperty("verification_waived_reason") String verificationWaivedReason,
            @JsonProperty("tests_waived_reason") String testsWaivedReason,
            @JsonProperty("rules_waived_reason") String rulesWaivedReason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.RecordDeliverable(targetEntity, targetId, kind, deliverableRef,
                    reasonOr(defaultReason), location, summary, checkRef, checkResult, checkedAt, markDone, attachmentId,
                    verificationWaivedReason, testsWaivedReason, rulesWaivedReason);
        }
    }

    /** {@code ledger_record_verification} inside a batch. */
    record RecordVerification(@JsonProperty("project_id") String projectId,
            @JsonProperty("targets") List<VerificationTarget> targets,
            @JsonProperty("method_summary") String methodSummary,
            @JsonProperty("items") List<VerificationItem> items,
            @JsonProperty("result") @Choice(from = VerificationVerdict.class) String result,
            @JsonProperty("reason") String reason, @JsonProperty("performed_at") String performedAt,
            @JsonProperty("environment") String environment,
            @JsonProperty("attachment_ids") List<String> attachmentIds) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.RecordVerification(projectId, VerificationTarget.inputs(targets), methodSummary,
                    VerificationItem.inputs(items), result, reasonOr(defaultReason), performedAt, environment,
                    attachmentIds);
        }
    }

    /** A selector added to or taken from the test scope of an issue or a task. */
    record TestScope(@JsonProperty("project_id") String projectId,
            @JsonProperty("entity") String entity,
            @JsonProperty("id") String id, @JsonProperty("action") String action,
            @JsonProperty("milestone_id") String milestoneId, @JsonProperty("milestone") String milestone,
            @JsonProperty("mode") String mode,
            @JsonProperty("kind") String kind,
            @JsonProperty("pattern") String pattern, @JsonProperty("selector_no") Integer selectorNo,
            @JsonProperty("reason") String reason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.TestScope(projectId, entity, id, action, milestoneId, milestone, mode, kind, pattern,
                    selectorNo, reasonOr(defaultReason));
        }
    }

    /** A waiver of a test case asked for or taken back. */
    record TestWaiver(@JsonProperty("project_id") String projectId,
            @JsonProperty("action") String action,
            @JsonProperty("milestone_id") @Nullable String milestoneId, @JsonProperty("milestone") @Nullable String milestone,
            @JsonProperty("case_id") @Nullable String caseId,
            @JsonProperty("kind") String kind,
            @JsonProperty("waiver_id") @Nullable String waiverId, @JsonProperty("expected_version") @Nullable Long expectedVersion,
            @JsonProperty("reason") @Nullable String reason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.TestWaiver(projectId, action, milestoneId, milestone, caseId, kind, waiverId,
                    expectedVersion, reasonOr(defaultReason));
        }
    }

    /** A tag of the test cases of a project made, renamed, retired or brought back. */
    record TestTag(@JsonProperty("project_id") String projectId, @JsonProperty("action") String action,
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
            @JsonProperty("purpose") String purpose, @JsonProperty("preconditions") @Nullable String preconditions,
            @JsonProperty("inputs") @Nullable String inputs, @JsonProperty("steps") @Nullable String steps,
            @JsonProperty("expected_result") @Nullable String expectedResult,
            @JsonProperty("postconditions") @Nullable String postconditions,
            @JsonProperty("environment") @Nullable String environment,
            @JsonProperty("priority") @Choice(fixed = "", from = org.veridger.domain.rule.TestCasePriority.class) String priority,
            @JsonProperty("tags") @Nullable List<String> tags,
            @JsonProperty("state") @Choice(from = org.veridger.domain.rule.TestCaseState.class) @Nullable String state,
            @JsonProperty("milestone_ids") @Nullable List<String> milestoneIds,
            @JsonProperty("milestones") @Nullable List<String> milestones,
            @JsonProperty("spec_ids") @Nullable List<String> specIds,
            @JsonProperty("reason") @Nullable String reason) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.TestCaseSave(projectId, id, expectedVersion, kind, title, purpose, preconditions,
                    inputs, steps, expectedResult, postconditions, environment, priority, tags, state, milestoneIds,
                    milestones, specIds, reasonOr(defaultReason));
        }
    }

    record RecordCase(@JsonProperty("issue_id") String issueId, @JsonProperty("observation") String observation,
            @JsonProperty("reason") String reason, @JsonProperty("evidence") String evidence,
            @JsonProperty("source_quote") String sourceQuote, @JsonProperty("observed_at") String observedAt,
            @JsonProperty("attachment_id") String attachmentId) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.RecordCase(issueId, observation, reasonOr(defaultReason), evidence, sourceQuote,
                    observedAt, attachmentId);
        }
    }

    record Link(@JsonProperty("kind") @CommonCode(group = CodeGroup.RELATION_KIND,
                    fixed = {"issue_task", "issue_spec", "spec_task", "criterion_task", "criterion_issue",
                        "criterion_spec", "issue_rule", "test_case_milestone", "test_case_spec"}) String kind,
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

    record Milestone(@JsonProperty("project_id") String projectId, @JsonProperty("name") String name,
            @JsonProperty("reason") String reason, @JsonProperty("create") Boolean create,
            @JsonProperty("milestone_id") String milestoneId,
            @JsonProperty("description") String description,
            @JsonProperty("link_items") MilestoneItems linkItems,
            @JsonProperty("unlink_items") MilestoneItems unlinkItems,
            @JsonProperty("move_before_id") String moveBeforeId,
            @JsonProperty("move_after_id") String moveAfterId,
            @JsonProperty("move_to") String moveTo) implements BatchOp {

        @Override
        public BatchOpInput toInput(@Nullable String defaultReason) {
            return new BatchOpInput.Milestone(projectId, name, reasonOr(defaultReason), create, milestoneId,
                    description, linkItems, unlinkItems, moveBeforeId, moveAfterId, moveTo);
        }
    }
}
