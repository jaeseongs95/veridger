// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.veridger.application.json.PatchText;
import org.veridger.domain.value.Patch;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * Editable {@code fields} of an issue, specification, task, or milestone criterion as wire patches:
 * omitted or JSON {@code null} means {@link Patch#absent}, empty text clears an optional field.
 */
public record FieldsInput(
        @JsonProperty("project_id") @JsonDeserialize(using = PatchText.class) Patch<String> projectId,
        @JsonProperty("parent_id") @JsonDeserialize(using = PatchText.class) Patch<String> parentId,
        @JsonProperty("title") @JsonDeserialize(using = PatchText.class) Patch<String> title,
        @JsonProperty("category") @JsonDeserialize(using = PatchText.class) Patch<String> category,
        @JsonProperty("severity") @JsonDeserialize(using = PatchText.class) Patch<String> severity,
        @JsonProperty("symptom") @JsonDeserialize(using = PatchText.class) Patch<String> symptom,
        @JsonProperty("root_cause") @JsonDeserialize(using = PatchText.class) Patch<String> rootCause,
        @JsonProperty("summary") @JsonDeserialize(using = PatchText.class) Patch<String> summary,
        @JsonProperty("acceptance_criteria") @JsonDeserialize(using = PatchText.class) Patch<String> acceptanceCriteria,
        @JsonProperty("priority") @JsonDeserialize(using = PatchText.class) Patch<String> priority,
        @JsonProperty("owner_actor_id") @JsonDeserialize(using = PatchText.class) Patch<String> ownerActorId,
        @JsonProperty("purpose") @JsonDeserialize(using = PatchText.class) Patch<String> purpose,
        @JsonProperty("success_condition") @JsonDeserialize(using = PatchText.class) Patch<String> successCondition,
        @JsonProperty("origin_ref") @JsonDeserialize(using = PatchText.class) Patch<String> originRef,
        @JsonProperty("origin_quote") @JsonDeserialize(using = PatchText.class) Patch<String> originQuote,
        @JsonProperty("milestone") @JsonDeserialize(using = PatchText.class) Patch<String> milestone,
        @JsonProperty("goal_label") @JsonDeserialize(using = PatchText.class) Patch<String> goalLabel,
        @JsonProperty("code") @JsonDeserialize(using = PatchText.class) Patch<String> code,
        @JsonProperty("criterion_text") @JsonDeserialize(using = PatchText.class) Patch<String> criterionText,
        @JsonProperty("milestone_id") @JsonDeserialize(using = PatchText.class) Patch<String> milestoneId) {

    /** The fields without a milestone id (the milestone, if any, is named by its name). */
    public FieldsInput(@Nullable Patch<String> projectId, @Nullable Patch<String> parentId,
            @Nullable Patch<String> title, @Nullable Patch<String> category, @Nullable Patch<String> severity,
            @Nullable Patch<String> symptom, @Nullable Patch<String> rootCause, @Nullable Patch<String> summary,
            @Nullable Patch<String> acceptanceCriteria, @Nullable Patch<String> priority,
            @Nullable Patch<String> ownerActorId, @Nullable Patch<String> purpose,
            @Nullable Patch<String> successCondition, @Nullable Patch<String> originRef,
            @Nullable Patch<String> originQuote, @Nullable Patch<String> milestone,
            @Nullable Patch<String> goalLabel, @Nullable Patch<String> code, @Nullable Patch<String> criterionText) {
        this(projectId, parentId, title, category, severity, symptom, rootCause, summary, acceptanceCriteria, priority,
                ownerActorId, purpose, successCondition, originRef, originQuote, milestone, goalLabel, code, criterionText,
                null);
    }

    public FieldsInput(@Nullable Patch<String> projectId, @Nullable Patch<String> parentId,
            @Nullable Patch<String> title, @Nullable Patch<String> category, @Nullable Patch<String> severity,
            @Nullable Patch<String> symptom, @Nullable Patch<String> rootCause, @Nullable Patch<String> summary,
            @Nullable Patch<String> acceptanceCriteria, @Nullable Patch<String> priority,
            @Nullable Patch<String> ownerActorId, @Nullable Patch<String> purpose,
            @Nullable Patch<String> successCondition, @Nullable Patch<String> originRef,
            @Nullable Patch<String> originQuote, @Nullable Patch<String> milestone,
            @Nullable Patch<String> goalLabel, @Nullable Patch<String> code, @Nullable Patch<String> criterionText,
            @Nullable Patch<String> milestoneId) {
        this.projectId = orAbsent(projectId);
        this.parentId = orAbsent(parentId);
        this.title = orAbsent(title);
        this.category = orAbsent(category);
        this.severity = orAbsent(severity);
        this.symptom = orAbsent(symptom);
        this.rootCause = orAbsent(rootCause);
        this.summary = orAbsent(summary);
        this.acceptanceCriteria = orAbsent(acceptanceCriteria);
        this.priority = orAbsent(priority);
        this.ownerActorId = orAbsent(ownerActorId);
        this.purpose = orAbsent(purpose);
        this.successCondition = orAbsent(successCondition);
        this.originRef = orAbsent(originRef);
        this.originQuote = orAbsent(originQuote);
        this.milestone = orAbsent(milestone);
        this.goalLabel = orAbsent(goalLabel);
        this.code = orAbsent(code);
        this.criterionText = orAbsent(criterionText);
        this.milestoneId = orAbsent(milestoneId);
    }

    private static Patch<String> orAbsent(@Nullable Patch<String> patch) {
        return patch == null ? Patch.absent() : patch;
    }

    /** A text of a flat tool as a patch: a text (an empty one clears an optional field) is set, no text is not mentioned. */
    public static Patch<String> text(@Nullable String value) {
        return value == null ? Patch.absent() : Patch.set(value);
    }

    /** The fields of {@code ledger_issue_save}. */
    public static FieldsInput issue(@Nullable String projectId, @Nullable String title, @Nullable String category,
            @Nullable String severity, @Nullable String symptom, @Nullable String rootCause,
            @Nullable String ownerActorId) {
        return new FieldsInput(text(projectId), null, text(title), text(category), text(severity), text(symptom),
                text(rootCause), null, null, null, text(ownerActorId), null, null, null, null, null, null, null, null);
    }

    /** The fields of {@code ledger_spec_save}. */
    public static FieldsInput spec(@Nullable String projectId, @Nullable String parentId, @Nullable String title,
            @Nullable String summary, @Nullable String acceptanceCriteria, @Nullable String priority,
            @Nullable String ownerActorId, @Nullable String originRef, @Nullable String originQuote) {
        return new FieldsInput(text(projectId), text(parentId), text(title), null, null, null, null, text(summary),
                text(acceptanceCriteria), text(priority), text(ownerActorId), null, null, text(originRef),
                text(originQuote), null, null, null, null);
    }

    /** The fields of {@code ledger_task_save}. */
    public static FieldsInput task(@Nullable String projectId, @Nullable String title, @Nullable String purpose,
            @Nullable String successCondition, @Nullable String ownerActorId, @Nullable String originRef,
            @Nullable String originQuote) {
        return new FieldsInput(text(projectId), null, text(title), null, null, null, null, null, null, null,
                text(ownerActorId), text(purpose), text(successCondition), text(originRef), text(originQuote), null,
                null, null, null);
    }

    /** The fields of {@code ledger_criterion_save}. */
    public static FieldsInput criterion(@Nullable String projectId, @Nullable String milestone,
            @Nullable String goalLabel, @Nullable String code, @Nullable String criterionText) {
        return criterion(projectId, milestone, null, goalLabel, code, criterionText);
    }

    /** The fields of {@code ledger_criterion_save}, with the milestone named by its name, its id, or both. */
    public static FieldsInput criterion(@Nullable String projectId, @Nullable String milestone,
            @Nullable String milestoneId, @Nullable String goalLabel, @Nullable String code,
            @Nullable String criterionText) {
        return new FieldsInput(text(projectId), null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, text(milestone), text(goalLabel), text(code), text(criterionText), text(milestoneId));
    }

    /** Mentioned keys in contract order. */
    Map<String, Patch<String>> mentioned() {
        Map<String, Patch<String>> keys = new LinkedHashMap<>();
        put(keys, "project_id", projectId);
        put(keys, "parent_id", parentId);
        put(keys, "title", title);
        put(keys, "category", category);
        put(keys, "severity", severity);
        put(keys, "symptom", symptom);
        put(keys, "root_cause", rootCause);
        put(keys, "summary", summary);
        put(keys, "acceptance_criteria", acceptanceCriteria);
        put(keys, "priority", priority);
        put(keys, "owner_actor_id", ownerActorId);
        put(keys, "purpose", purpose);
        put(keys, "success_condition", successCondition);
        put(keys, "origin_ref", originRef);
        put(keys, "origin_quote", originQuote);
        put(keys, "milestone", milestone);
        put(keys, "milestone_id", milestoneId);
        put(keys, "goal_label", goalLabel);
        put(keys, "code", code);
        put(keys, "criterion_text", criterionText);
        return keys;
    }

    private static void put(Map<String, Patch<String>> keys, String key, Patch<String> patch) {
        if (patch.mentioned()) {
            keys.put(key, patch);
        }
    }
}
