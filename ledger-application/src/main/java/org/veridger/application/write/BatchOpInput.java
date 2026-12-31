// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.validation.constraints.NotNull;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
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
    @JsonSubTypes.Type(value = BatchOpInput.TestLink.class, name = "test_link"),
    @JsonSubTypes.Type(value = BatchOpInput.TestTag.class, name = "test_tag"),
    @JsonSubTypes.Type(value = BatchOpInput.Purpose.class, name = "purpose"),
    @JsonSubTypes.Type(value = BatchOpInput.TestCaseSave.class, name = "test_case_save")
})
public sealed interface BatchOpInput {

    String REQUIRED = "{reason.REQUIRED}";

    record Save(@NotNull(message = REQUIRED) String entity, @NotNull(message = REQUIRED) @Nullable FieldsInput fields,
            @NotNull(message = REQUIRED) @Nullable String reason, @Nullable String id, @Nullable Long expectedVersion,
            @Nullable String milestone, @Nullable String milestoneId) implements BatchOpInput {
        public static Save of(String entity, @Nullable FieldsInput fields, @Nullable String reason, @Nullable String id,
                @Nullable Long expectedVersion) {
            return new Save(entity, fields, reason, id, expectedVersion, null, null);
        }

        public static Save of(String entity, @Nullable FieldsInput fields, @Nullable String reason, @Nullable String id,
                @Nullable Long expectedVersion, @Nullable String milestone) {
            return new Save(entity, fields, reason, id, expectedVersion, milestone, null);
        }
    }

    record Transition(@NotNull(message = REQUIRED) String entity, @NotNull(message = REQUIRED) String id,
            @NotNull(message = REQUIRED) @Nullable Long expectedVersion,
            @NotNull(message = REQUIRED) @Nullable String to,
            @NotNull(message = REQUIRED) @Nullable String reason, @Nullable String evidenceUri, @Nullable String evidenceSha256,
            @Nullable String mergedInto, @Nullable String attachmentId, @Nullable String testsWaivedReason) implements BatchOpInput {

        public static Transition of(String entity, String id, @Nullable Long expectedVersion, @Nullable String to, @Nullable String reason,
                @Nullable String evidenceUri, @Nullable String evidenceSha256, @Nullable String mergedInto,
                @Nullable String attachmentId) {
            return new Transition(entity, id, expectedVersion, to, reason, evidenceUri, evidenceSha256, mergedInto, attachmentId, null);
        }
    }

    record RecordDeliverable(@NotNull(message = REQUIRED) String targetEntity,
            @NotNull(message = REQUIRED) String targetId, @NotNull(message = REQUIRED) String kind,
            @NotNull(message = REQUIRED) @Nullable String deliverableRef, @NotNull(message = REQUIRED) @Nullable String reason,
            @Nullable String location, @NotNull(message = REQUIRED) String summary, @Nullable String checkRef,
            @Nullable String checkResult, @Nullable String checkedAt, @Nullable Boolean markDone,
            @Nullable String attachmentId, @Nullable String testsWaivedReason, @Nullable Long expectedVersion)
            implements BatchOpInput {

        /** A deliverable that is new or changes nothing, for work that keeps its state. */
        public static RecordDeliverable of(String targetEntity, String targetId, String kind, @Nullable String deliverableRef,
                @Nullable String reason,
                @Nullable String location, String summary, @Nullable String checkRef, @Nullable String checkResult,
                @Nullable String checkedAt, @Nullable Boolean markDone, @Nullable String attachmentId) {
            return new RecordDeliverable(targetEntity, targetId, kind, deliverableRef, reason, location, summary, checkRef, checkResult, checkedAt,
                    markDone, attachmentId, null, null);
        }
    }

    record RecordCase(@NotNull(message = REQUIRED) String issueId,
            @NotNull(message = REQUIRED) @Nullable String observation,
            @NotNull(message = REQUIRED) @Nullable String reason, @Nullable String evidence, @Nullable String sourceQuote,
            @Nullable String observedAt, @Nullable String attachmentId) implements BatchOpInput {
    }

    record Link(@NotNull(message = REQUIRED) @Nullable String kind, @NotNull(message = REQUIRED) @Nullable String a,
            @NotNull(message = REQUIRED) @Nullable String b, @NotNull(message = REQUIRED) @Nullable String reason,
            @Nullable Boolean remove) implements BatchOpInput {
    }

    record Correct(@NotNull(message = REQUIRED) @Nullable Long historyId, @NotNull(message = REQUIRED) @Nullable String reason,
            @Nullable String attachmentId) implements BatchOpInput {
    }

    /**
     * A change of one milestone: {@code create} makes it (last in the order of its project); otherwise it is the milestone of
     * {@code milestoneId}, whose name becomes {@code name} when one is given, or else the milestone named {@code name}. At
     * most one of {@code moveBeforeId}, {@code moveAfterId} (milestone ids of the project) and {@code moveTo}
     * ({@code first} or {@code last}) moves it in that order. {@code expectedVersion} is the version that the author read,
     * which a change of the name, the description or the place needs.
     */
    record Milestone(@NotNull(message = REQUIRED) String projectId, @Nullable String name,
            @NotNull(message = REQUIRED) @Nullable String reason, @Nullable Boolean create, @Nullable String milestoneId,
            @Nullable String description, @Nullable MilestoneItems linkItems, @Nullable MilestoneItems unlinkItems,
            @Nullable String moveBeforeId, @Nullable String moveAfterId, @Nullable String moveTo,
            @Nullable Long expectedVersion)
            implements BatchOpInput {

        /** A creation or a change of links by name, without a milestone id, a move or a version. */
        public static Milestone of(String projectId, @Nullable String name, @Nullable String reason, @Nullable Boolean create,
                @Nullable String description, @Nullable MilestoneItems linkItems,
                @Nullable MilestoneItems unlinkItems) {
            return new Milestone(projectId, name, reason, create, null, description, linkItems, unlinkItems, null, null, null, null);
        }
    }

    /** A verification record ({@code ledger_record_verification} in a batch). */
    record RecordVerification(@NotNull(message = REQUIRED) String projectId,
            @NotNull(message = REQUIRED) @Nullable List<RecordVerificationCommand.@Nullable TargetInput> targets,
            @NotNull(message = REQUIRED) String methodSummary,
            @NotNull(message = REQUIRED) @Nullable List<RecordVerificationCommand.@Nullable ItemInput> items,
            @NotNull(message = REQUIRED) String result, @NotNull(message = REQUIRED) @Nullable String reason,
            @Nullable String performedAt, @Nullable String environment, @Nullable List<@Nullable String> attachmentIds)
            implements BatchOpInput {
    }

    /** A link of a record to the test cases that check it, added, taken away or carried ({@link TestLinkCommand}). */
    record TestLink(@NotNull(message = REQUIRED) String projectId, @NotNull(message = REQUIRED) String entity,
            @NotNull(message = REQUIRED) String id, @NotNull(message = REQUIRED) String action,
            @Nullable String milestoneId, @Nullable String milestone, @Nullable String mode, @Nullable String kind,
            @Nullable String pattern, @Nullable Integer item, @Nullable Integer linkNo,
            @NotNull(message = REQUIRED) @Nullable String reason) implements BatchOpInput {
    }

    /** A tag of the test cases of a project made or changed ({@link TestTagCommand}). */
    record TestTag(@NotNull(message = REQUIRED) String projectId, @NotNull(message = REQUIRED) String action,
            @NotNull(message = REQUIRED) String code, @Nullable String name, @Nullable Long expectedVersion,
            @NotNull(message = REQUIRED) @Nullable String reason) implements BatchOpInput {
    }

    /** A purpose of a project proposed, or a change of a confirmed one proposed ({@link PurposeCommand}). */
    record Purpose(@NotNull(message = REQUIRED) String projectId, @NotNull(message = REQUIRED) String action,
            @Nullable String id, @Nullable String purposeText, @Nullable Long expectedVersion,
            @NotNull(message = REQUIRED) @Nullable String reason) implements BatchOpInput {
    }

    /** A single test case created or updated inside a batch ({@link TestCaseSaveCommand}). */
    record TestCaseSave(@NotNull(message = REQUIRED) String projectId, @Nullable String id,
            @Nullable Long expectedVersion, @Nullable String kind, @Nullable String title,
            @Nullable String summary, @Nullable String purpose, @Nullable String preconditions, @Nullable String inputs, @Nullable String steps,
            @Nullable String expectedResult, @Nullable String postconditions, @Nullable String environment,
            @Nullable String priority, @Nullable List<@Nullable String> tags, @Nullable String state,
            @Nullable List<@Nullable String> milestoneIds, @Nullable List<@Nullable String> milestones,
            @NotNull(message = REQUIRED) @Nullable String reason) implements BatchOpInput {
    }

    record MilestoneItems(@Nullable List<@Nullable String> issue, @Nullable List<@Nullable String> spec,
            @Nullable List<@Nullable String> task) {
        Map<HistoryEntity, List<@Nullable String>> byEntity() {
            Map<HistoryEntity, List<@Nullable String>> ids = new EnumMap<>(HistoryEntity.class);
            if (issue != null) {
                ids.put(HistoryEntity.ISSUE, issue);
            }
            if (spec != null) {
                ids.put(HistoryEntity.SPEC, spec);
            }
            if (task != null) {
                ids.put(HistoryEntity.TASK, task);
            }
            return ids;
        }
    }
}
