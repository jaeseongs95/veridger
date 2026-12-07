// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.LinkedHashMap;
import java.util.Map;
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
    public FieldsInput(Patch<String> projectId, Patch<String> parentId, Patch<String> title, Patch<String> category,
            Patch<String> severity, Patch<String> symptom, Patch<String> rootCause, Patch<String> summary,
            Patch<String> acceptanceCriteria, Patch<String> priority, Patch<String> ownerActorId, Patch<String> purpose,
            Patch<String> successCondition, Patch<String> originRef, Patch<String> originQuote, Patch<String> milestone,
            Patch<String> goalLabel, Patch<String> code, Patch<String> criterionText) {
        this(projectId, parentId, title, category, severity, symptom, rootCause, summary, acceptanceCriteria, priority,
                ownerActorId, purpose, successCondition, originRef, originQuote, milestone, goalLabel, code, criterionText,
                null);
    }

    public FieldsInput {
        projectId = orAbsent(projectId);
        parentId = orAbsent(parentId);
        title = orAbsent(title);
        category = orAbsent(category);
        severity = orAbsent(severity);
        symptom = orAbsent(symptom);
        rootCause = orAbsent(rootCause);
        summary = orAbsent(summary);
        acceptanceCriteria = orAbsent(acceptanceCriteria);
        priority = orAbsent(priority);
        ownerActorId = orAbsent(ownerActorId);
        purpose = orAbsent(purpose);
        successCondition = orAbsent(successCondition);
        originRef = orAbsent(originRef);
        originQuote = orAbsent(originQuote);
        milestone = orAbsent(milestone);
        goalLabel = orAbsent(goalLabel);
        code = orAbsent(code);
        criterionText = orAbsent(criterionText);
        milestoneId = orAbsent(milestoneId);
    }

    private static Patch<String> orAbsent(Patch<String> patch) {
        return patch == null ? Patch.absent() : patch;
    }

    /** A text of a flat tool as a patch: a text (an empty one clears an optional field) is set, no text is not mentioned. */
    public static Patch<String> text(String value) {
        return value == null ? Patch.absent() : Patch.set(value);
    }

    /** The fields of {@code ledger_issue_save}. */
    public static FieldsInput issue(String projectId, String title, String category, String severity, String symptom,
            String rootCause, String ownerActorId) {
        return new FieldsInput(text(projectId), null, text(title), text(category), text(severity), text(symptom),
                text(rootCause), null, null, null, text(ownerActorId), null, null, null, null, null, null, null, null);
    }

    /** The fields of {@code ledger_spec_save}. */
    public static FieldsInput spec(String projectId, String parentId, String title, String summary,
            String acceptanceCriteria, String priority, String ownerActorId, String originRef, String originQuote) {
        return new FieldsInput(text(projectId), text(parentId), text(title), null, null, null, null, text(summary),
                text(acceptanceCriteria), text(priority), text(ownerActorId), null, null, text(originRef),
                text(originQuote), null, null, null, null);
    }

    /** The fields of {@code ledger_task_save}. */
    public static FieldsInput task(String projectId, String title, String purpose, String successCondition,
            String ownerActorId, String originRef, String originQuote) {
        return new FieldsInput(text(projectId), null, text(title), null, null, null, null, null, null, null,
                text(ownerActorId), text(purpose), text(successCondition), text(originRef), text(originQuote), null,
                null, null, null);
    }

    /** The fields of {@code ledger_criterion_save}. */
    public static FieldsInput criterion(String projectId, String milestone, String goalLabel, String code,
            String criterionText) {
        return criterion(projectId, milestone, null, goalLabel, code, criterionText);
    }

    /** The fields of {@code ledger_criterion_save}, with the milestone named by its name, its id, or both. */
    public static FieldsInput criterion(String projectId, String milestone, String milestoneId, String goalLabel,
            String code, String criterionText) {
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
