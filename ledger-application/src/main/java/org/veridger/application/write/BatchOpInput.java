// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.validation.constraints.NotNull;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.veridger.domain.rule.HistoryEntity;

/**
 * One operation inside {@code ledger_batch}; {@code op} selects the concrete record.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "op")
@JsonSubTypes({
    @JsonSubTypes.Type(value = BatchOpInput.Save.class, name = "save"),
    @JsonSubTypes.Type(value = BatchOpInput.Transition.class, name = "transition"),
    @JsonSubTypes.Type(value = BatchOpInput.RecordDeliverable.class, name = "record_deliverable"),
    @JsonSubTypes.Type(value = BatchOpInput.RecordCase.class, name = "record_case"),
    @JsonSubTypes.Type(value = BatchOpInput.Link.class, name = "link"),
    @JsonSubTypes.Type(value = BatchOpInput.Correct.class, name = "correct"),
    @JsonSubTypes.Type(value = BatchOpInput.Milestone.class, name = "milestone"),
    @JsonSubTypes.Type(value = BatchOpInput.RecordVerification.class, name = "record_verification"),
    @JsonSubTypes.Type(value = BatchOpInput.TestScope.class, name = "test_scope"),
    @JsonSubTypes.Type(value = BatchOpInput.TestWaiver.class, name = "test_waiver"),
    @JsonSubTypes.Type(value = BatchOpInput.TestCaseSave.class, name = "test_case_save")
})
public sealed interface BatchOpInput {

    String REQUIRED = "{reason.REQUIRED}";

    record Save(@NotNull(message = REQUIRED) String entity, @NotNull(message = REQUIRED) FieldsInput fields,
            @NotNull(message = REQUIRED) String reason, String id, Long expectedVersion,
            String milestone, String milestoneId) implements BatchOpInput {
        public Save(String entity, FieldsInput fields, String reason, String id, Long expectedVersion) {
            this(entity, fields, reason, id, expectedVersion, null, null);
        }

        public Save(String entity, FieldsInput fields, String reason, String id, Long expectedVersion,
                String milestone) {
            this(entity, fields, reason, id, expectedVersion, milestone, null);
        }
    }

    record Transition(@NotNull(message = REQUIRED) String entity, @NotNull(message = REQUIRED) String id,
            @NotNull(message = REQUIRED) Long expectedVersion, @NotNull(message = REQUIRED) String to,
            @NotNull(message = REQUIRED) String reason, String evidenceUri, String evidenceSha256, String mergedInto,
            String attachmentId, String verificationWaivedReason, String testsWaivedReason,
            String rulesWaivedReason) implements BatchOpInput {

        public Transition(String entity, String id, Long expectedVersion, String to, String reason, String evidenceUri,
                String evidenceSha256, String mergedInto, String attachmentId, String verificationWaivedReason,
                String testsWaivedReason) {
            this(entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                    verificationWaivedReason, testsWaivedReason, null);
        }

        public Transition(String entity, String id, Long expectedVersion, String to, String reason, String evidenceUri,
                String evidenceSha256, String mergedInto, String attachmentId, String verificationWaivedReason) {
            this(entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId,
                    verificationWaivedReason, null, null);
        }

        public Transition(String entity, String id, Long expectedVersion, String to, String reason, String evidenceUri,
                String evidenceSha256, String mergedInto, String attachmentId) {
            this(entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId, null);
        }
    }

    record RecordDeliverable(@NotNull(message = REQUIRED) String targetEntity,
            @NotNull(message = REQUIRED) String targetId, @NotNull(message = REQUIRED) String kind,
            @NotNull(message = REQUIRED) String deliverableRef, @NotNull(message = REQUIRED) String reason,
            String location, @NotNull(message = REQUIRED) String summary, String checkRef, String checkResult,
            String checkedAt, Boolean markDone, String attachmentId, String verificationWaivedReason,
            String testsWaivedReason, String rulesWaivedReason) implements BatchOpInput {

        public RecordDeliverable(String targetEntity, String targetId, String kind, String deliverableRef, String reason,
                String location, String summary, String checkRef, String checkResult, String checkedAt, Boolean markDone,
                String attachmentId, String verificationWaivedReason, String testsWaivedReason) {
            this(targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef, checkResult,
                    checkedAt, markDone, attachmentId, verificationWaivedReason, testsWaivedReason, null);
        }

        public RecordDeliverable(String targetEntity, String targetId, String kind, String deliverableRef, String reason,
                String location, String summary, String checkRef, String checkResult, String checkedAt, Boolean markDone,
                String attachmentId, String verificationWaivedReason) {
            this(targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef, checkResult,
                    checkedAt, markDone, attachmentId, verificationWaivedReason, null, null);
        }

        public RecordDeliverable(String targetEntity, String targetId, String kind, String deliverableRef, String reason,
                String location, String summary, String checkRef, String checkResult, String checkedAt, Boolean markDone,
                String attachmentId) {
            this(targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef, checkResult, checkedAt,
                    markDone, attachmentId, null);
        }
    }

    record RecordCase(@NotNull(message = REQUIRED) String issueId, @NotNull(message = REQUIRED) String observation,
            @NotNull(message = REQUIRED) String reason, String evidence, String sourceQuote, String observedAt,
            String attachmentId) implements BatchOpInput {
    }

    record Link(@NotNull(message = REQUIRED) String kind, @NotNull(message = REQUIRED) String a,
            @NotNull(message = REQUIRED) String b, @NotNull(message = REQUIRED) String reason, Boolean remove)
            implements BatchOpInput {
    }

    record Correct(@NotNull(message = REQUIRED) Long historyId, @NotNull(message = REQUIRED) String reason,
            String attachmentId) implements BatchOpInput {
    }

    /**
     * A change of one milestone: {@code create} makes it (last in the order of its project); otherwise it is the milestone of
     * {@code milestoneId}, whose name becomes {@code name} when one is given, or else the milestone named {@code name}. At
     * most one of {@code moveBeforeId}, {@code moveAfterId} (milestone ids of the project) and {@code moveTo}
     * ({@code first} or {@code last}) moves it in that order.
     */
    record Milestone(@NotNull(message = REQUIRED) String projectId, String name,
            @NotNull(message = REQUIRED) String reason, Boolean create, String milestoneId, String description,
            MilestoneItems linkItems, MilestoneItems unlinkItems, String moveBeforeId, String moveAfterId,
            String moveTo) implements BatchOpInput {

        /** A creation, a change by name or a change of links, without a milestone id and without a move. */
        public Milestone(String projectId, String name, String reason, Boolean create, String description,
                MilestoneItems linkItems, MilestoneItems unlinkItems) {
            this(projectId, name, reason, create, null, description, linkItems, unlinkItems, null, null, null);
        }
    }

    /** A verification record ({@code ledger_record_verification} in a batch). */
    record RecordVerification(@NotNull(message = REQUIRED) String projectId,
            @NotNull(message = REQUIRED) List<RecordVerificationCommand.TargetInput> targets,
            @NotNull(message = REQUIRED) String methodSummary,
            @NotNull(message = REQUIRED) List<RecordVerificationCommand.ItemInput> items,
            @NotNull(message = REQUIRED) String result, @NotNull(message = REQUIRED) String reason, String performedAt,
            String environment, List<String> attachmentIds) implements BatchOpInput {
    }

    /** A selector added to or taken from the test scope of an issue or a task ({@link TestScopeCommand}). */
    record TestScope(@NotNull(message = REQUIRED) String projectId, @NotNull(message = REQUIRED) String entity,
            @NotNull(message = REQUIRED) String id, @NotNull(message = REQUIRED) String action, String milestoneId,
            String milestone, String mode, String kind, String pattern, Integer selectorNo, String reason)
            implements BatchOpInput {
    }

    /** A waiver of a test case asked or taken back ({@link TestWaiverCommand}). */
    record TestWaiver(@NotNull(message = REQUIRED) String projectId, @NotNull(message = REQUIRED) String action,
            String milestoneId, String milestone, String caseId, String testRef, String kind, String waiverId,
            Long expectedVersion, String reason) implements BatchOpInput {
    }

    /** A single test case created or updated inside a batch ({@link TestCaseSaveCommand}). */
    record TestCaseSave(@NotNull(message = REQUIRED) String projectId, String id, Long expectedVersion, String kind,
            String title, String purpose, String preconditions, String steps, String expectedResult, String priority,
            String testRef, String framework, String sourcePath, List<String> tags, String state,
            List<String> milestoneIds, List<String> milestones, @NotNull(message = REQUIRED) String reason)
            implements BatchOpInput {
    }

    record MilestoneItems(List<String> issue, List<String> spec, List<String> task) {
        Map<HistoryEntity, List<String>> byEntity() {
            Map<HistoryEntity, List<String>> ids = new EnumMap<>(HistoryEntity.class);
            ids.put(HistoryEntity.ISSUE, issue);
            ids.put(HistoryEntity.SPEC, spec);
            ids.put(HistoryEntity.TASK, task);
            ids.values().removeIf(Objects::isNull);
            return ids;
        }
    }
}
