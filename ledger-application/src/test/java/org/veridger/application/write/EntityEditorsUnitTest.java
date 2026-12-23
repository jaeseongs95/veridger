// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.Fields;
import org.veridger.domain.context.ActorScope;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Criterion;
import org.veridger.domain.model.CriterionFields;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.IssueFields;
import org.veridger.domain.model.Spec;
import org.veridger.domain.model.SpecFields;
import org.veridger.domain.model.Task;
import org.veridger.domain.model.TaskFields;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.CriterionId;
import org.veridger.domain.value.IssueId;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.SpecId;
import org.veridger.domain.value.TaskId;

/**
 * Pure unit tests for {@link EntityEditors} key sets, field parsing, mentioned patch extraction, and row projections.
 */
@VeridgerKind("UNIT")
class EntityEditorsUnitTest {

    private static final Instant NOW = Instant.parse("2026-11-05T10:00:00Z");
    private static final AuthorId ACTOR = AuthorId.of("claude:editor-unit");

    private final EntityEditors editors = new EntityEditors();

    static Stream<HistoryEntity> nonSaveableEntities() {
        return Stream.of(HistoryEntity.DELIVERABLE, HistoryEntity.ISSUE_TASK, HistoryEntity.ISSUE_SPEC,
                HistoryEntity.SPEC_TASK, HistoryEntity.ISSUE_RELATION, HistoryEntity.CRITERION_LINK,
                HistoryEntity.ISSUE_CASE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0863")
    @Test
    @DisplayName("Saveable entities return their exact editable keys and immutable key sets")
    void saveableKeysAndKeySets() {
        assertThat(editors.keys(HistoryEntity.ISSUE)).containsExactly("project_id", "title", "category", "severity",
                "symptom", "root_cause", "owner_actor_id");
        assertThat(editors.keys(HistoryEntity.SPEC)).containsExactly("project_id", "parent_id", "title", "summary",
                "acceptance_criteria", "priority", "owner_actor_id", "origin_ref", "origin_quote");
        assertThat(editors.keys(HistoryEntity.TASK)).containsExactly("project_id", "title", "purpose",
                "success_condition", "owner_actor_id", "origin_ref", "origin_quote");
        assertThat(editors.keys(HistoryEntity.CRITERION)).containsExactly("project_id", "milestone",
                "milestone_id", "goal_label", "code", "criterion_text");

        assertThat(editors.keySet(HistoryEntity.ISSUE)).isEqualTo(Set.copyOf(editors.keys(HistoryEntity.ISSUE)));
        assertThat(editors.keySet(HistoryEntity.SPEC)).isEqualTo(Set.copyOf(editors.keys(HistoryEntity.SPEC)));
        assertThat(editors.keySet(HistoryEntity.TASK)).isEqualTo(Set.copyOf(editors.keys(HistoryEntity.TASK)));
        assertThat(editors.keySet(HistoryEntity.CRITERION))
                .isEqualTo(Set.copyOf(editors.keys(HistoryEntity.CRITERION)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0861")
    @ParameterizedTest
    @MethodSource("nonSaveableEntities")
    @DisplayName("Non-saveable entities are rejected by keys, keySet, and parse with CANNOT_BE_SAVED")
    void nonSaveableEntitiesRejected(HistoryEntity entity) {
        assertThatThrownBy(() -> editors.keys(entity)).isInstanceOfSatisfying(ValidationException.class, e -> {
            assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
            assertThat(e.issues().getFirst().path()).isEqualTo("entity");
            assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.CANNOT_BE_SAVED);
            assertThat(e.issues().getFirst().allowed()).containsExactly("issue", "spec", "task", "criterion");
        });
        assertThatThrownBy(() -> editors.keySet(entity)).satisfies(
                refusal("entity", ValidationReason.CANNOT_BE_SAVED, entity.token()));
        assertThatThrownBy(() -> editors.parse(entity, Fields.of(Map.of())))
                .satisfies(refusal("entity", ValidationReason.CANNOT_BE_SAVED, entity.token()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0860")
    @Test
    @DisplayName("Null fields input and foreign field keys fail parse with structured validation issues")
    void parseRejectsNullInputAndForeignKeys() {
        assertThatThrownBy(() -> editors.parse(HistoryEntity.ISSUE, null))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                    assertThat(e.issues().getFirst().path()).isEqualTo("fields");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.REQUIRED);
                });

        assertThatThrownBy(() -> editors.parse(HistoryEntity.SPEC, Fields.of("symptom", "not for spec")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("fields.symptom");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.NOT_AN_EDITABLE_FIELD_OF);
                });

        assertThatThrownBy(() -> editors.parse(HistoryEntity.TASK, Fields.of("parent_id", "P1-S-0001")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("fields.parent_id");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.NOT_AN_EDITABLE_FIELD_OF);
                });

        assertThatThrownBy(() -> editors.parse(HistoryEntity.CRITERION, Fields.of("title", "not for criterion")))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("fields.title");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.NOT_AN_EDITABLE_FIELD_OF);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0862")
    @Test
    @DisplayName("Mentioned projects set and cleared patches for issue, spec, task, and criterion while omitting absent fields")
    void mentionedExtractsSetAndClearedFields() {
        Map<String, String> issueRaw = new LinkedHashMap<>();
        issueRaw.put("project_id", "p1");
        issueRaw.put("title", "Issue title");
        issueRaw.put("category", "ARC");
        issueRaw.put("severity", "P2");
        issueRaw.put("symptom", "");
        issueRaw.put("root_cause", "Cause");
        issueRaw.put("owner_actor_id", "");
        IssueFields issueFields = (IssueFields) editors.parse(HistoryEntity.ISSUE, Fields.of(issueRaw));
        Map<String, @Nullable String> issueMentioned = editors.mentioned(issueFields);
        assertThat(issueMentioned).containsEntry("project_id", "p1")
                .containsEntry("title", "Issue title")
                .containsEntry("category", "ARC")
                .containsEntry("severity", "P2")
                .containsEntry("symptom", "")
                .containsEntry("root_cause", "Cause")
                .containsEntry("owner_actor_id", null);

        Map<String, String> specRaw = new LinkedHashMap<>();
        specRaw.put("project_id", "p1");
        specRaw.put("parent_id", "");
        specRaw.put("title", "Spec title");
        specRaw.put("summary", "Summary");
        specRaw.put("acceptance_criteria", "Criteria");
        specRaw.put("priority", "HIGH");
        specRaw.put("owner_actor_id", ACTOR.value());
        specRaw.put("origin_ref", "ref-1");
        specRaw.put("origin_quote", "");
        SpecFields specFields = (SpecFields) editors.parse(HistoryEntity.SPEC, Fields.of(specRaw));
        Map<String, @Nullable String> specMentioned = editors.mentioned(specFields);
        assertThat(specMentioned).containsEntry("project_id", "p1")
                .containsEntry("parent_id", null)
                .containsEntry("title", "Spec title")
                .containsEntry("summary", "Summary")
                .containsEntry("acceptance_criteria", "Criteria")
                .containsEntry("priority", "HIGH")
                .containsEntry("owner_actor_id", ACTOR.value())
                .containsEntry("origin_ref", "ref-1")
                .containsEntry("origin_quote", null);

        Map<String, String> taskRaw = new LinkedHashMap<>();
        taskRaw.put("title", "Task title");
        taskRaw.put("owner_actor_id", "");
        TaskFields taskFields = (TaskFields) editors.parse(HistoryEntity.TASK, Fields.of(taskRaw));
        Map<String, @Nullable String> taskMentioned = editors.mentioned(taskFields);
        assertThat(taskMentioned).containsOnlyKeys("title", "owner_actor_id")
                .containsEntry("title", "Task title")
                .containsEntry("owner_actor_id", null);

        Map<String, String> critRaw = new LinkedHashMap<>();
        critRaw.put("project_id", "p1");
        critRaw.put("milestone", "M1");
        critRaw.put("goal_label", "");
        critRaw.put("code", "C1");
        critRaw.put("criterion_text", "Must pass");
        CriterionFields critFields = (CriterionFields) editors.parse(HistoryEntity.CRITERION, Fields.of(critRaw));
        Map<String, @Nullable String> critMentioned = editors.mentioned(critFields);
        assertThat(critMentioned).containsEntry("project_id", "p1")
                .containsEntry("milestone", "M1")
                .containsEntry("goal_label", null)
                .containsEntry("code", "C1")
                .containsEntry("criterion_text", "Must pass");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0864")
    @Test
    @DisplayName("Column projections map both present and null optional fields across all four entity types")
    void columnProjectionsHandlePresentAndNullOptionals() {
        IssueFields issueWithOwner = (IssueFields) editors.parse(HistoryEntity.ISSUE,
                Fields.of(Map.of("project_id", "p1", "title", "I1", "category", "ARC", "severity", "P2",
                        "symptom", "sym", "root_cause", "rc", "owner_actor_id", ACTOR.value())));
        IssueFields issueNoOwner = (IssueFields) editors.parse(HistoryEntity.ISSUE,
                Fields.of(Map.of("project_id", "p1", "title", "I2", "category", "ARC", "severity", "P2",
                        "symptom", "sym", "root_cause", "rc")));

        SpecFields specFull = (SpecFields) editors.parse(HistoryEntity.SPEC,
                Fields.of(Map.of("project_id", "p1", "parent_id", "P1-S-0001", "title", "S2", "summary", "sum",
                        "acceptance_criteria", "ac", "priority", "P1", "owner_actor_id", ACTOR.value(),
                        "origin_ref", "ref", "origin_quote", "quote")));
        SpecFields specMinimal = (SpecFields) editors.parse(HistoryEntity.SPEC,
                Fields.of(Map.of("project_id", "p1", "title", "S1", "summary", "sum", "acceptance_criteria", "ac")));

        TaskFields taskFull = (TaskFields) editors.parse(HistoryEntity.TASK,
                Fields.of(Map.of("project_id", "p1", "title", "T1", "purpose", "p", "success_condition", "sc",
                        "owner_actor_id", ACTOR.value(), "origin_ref", "ref", "origin_quote", "q")));
        TaskFields taskMinimal = (TaskFields) editors.parse(HistoryEntity.TASK,
                Fields.of(Map.of("project_id", "p1", "title", "T2", "purpose", "p", "success_condition", "sc")));

        CriterionFields critFields = (CriterionFields) editors.parse(HistoryEntity.CRITERION,
                Fields.of(Map.of("project_id", "p1", "milestone", "M1", "goal_label", "G1", "code", "C1",
                        "criterion_text", "text")));

        ScopedValue.where(ActorScope.CURRENT, ACTOR).run(() -> {
            Issue i1 = Issue.open(IssueId.of(ProjectCode.of("P1"), 1), issueWithOwner, NOW);
            Issue i2 = Issue.open(IssueId.of(ProjectCode.of("P1"), 2), issueNoOwner, NOW);
            assertThat(editors.columns(i1)).containsEntry("owner_actor_id", ACTOR.value())
                    .containsEntry("category", "ARC").containsEntry("severity", "P2");
            assertThat(editors.columns(i2)).containsEntry("owner_actor_id", null);

            Spec s1 = Spec.create(SpecId.issue(ProjectCode.of("P1"), 2), specFull, NOW);
            Spec s2 = Spec.create(SpecId.issue(ProjectCode.of("P1"), 1), specMinimal, NOW);
            assertThat(editors.columns(s1)).containsEntry("parent_id", "P1-S-0001")
                    .containsEntry("owner_actor_id", ACTOR.value()).containsEntry("origin_ref", "ref");
            assertThat(editors.columns(s2)).containsEntry("parent_id", null).containsEntry("owner_actor_id", null);

            Task t1 = Task.plan(TaskId.issue(ProjectCode.of("P1"), 1), taskFull, NOW);
            Task t2 = Task.plan(TaskId.issue(ProjectCode.of("P1"), 2), taskMinimal, NOW);
            assertThat(editors.columns(t1)).containsEntry("owner_actor_id", ACTOR.value())
                    .containsEntry("purpose", "p").containsEntry("success_condition", "sc");
            assertThat(editors.columns(t2)).containsEntry("owner_actor_id", null);

            Criterion c1 = Criterion.open(CriterionId.of("P1-C-1"), critFields, "ms-1");
            assertThat(editors.columns(c1, "M1")).containsExactly(
                    Map.entry("project_id", "p1"),
                    Map.entry("milestone", "M1"),
                    Map.entry("milestone_id", "ms-1"),
                    Map.entry("goal_label", "G1"),
                    Map.entry("code", "C1"),
                    Map.entry("criterion_text", "text"));
        });
    }
}
