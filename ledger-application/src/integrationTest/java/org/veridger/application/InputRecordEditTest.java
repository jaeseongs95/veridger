// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.history.Change;
import org.veridger.application.support.Expect;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;

/**
 * SVC-DIG-03: an edit through the input record of the three entities (and the criterion): a key that belongs to another
 * entity is refused with the keys of the entity, a cleared optional field is stored as cleared and recorded as before, a
 * key that is left out is not touched.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class InputRecordEditTest {

    private static final List<String> ISSUE_KEYS = List.of("project_id", "title", "category", "severity", "symptom",
            "root_cause", "owner_actor_id");
    private static final List<String> SPEC_KEYS = List.of("project_id", "parent_id", "title", "summary",
            "acceptance_criteria", "priority", "owner_actor_id", "origin_ref", "origin_quote");
    private static final List<String> TASK_KEYS = List.of("project_id", "title", "purpose", "success_condition",
            "owner_actor_id", "origin_ref", "origin_quote");
    private static final List<String> CRITERION_KEYS = List.of("project_id", "milestone", "milestone_id",
            "goal_label", "code", "criterion_text");

    private record Foreign(HistoryEntity entity, String id, String key, List<String> editable) {
    }

    private static void requireRefusedAsAnotherEntitysKey(Scenario s, Foreign foreign) {
        long historyBefore = s.history(foreign.entity(), foreign.id()).size();
        LedgerException failure = Expect.failure(() -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit(foreign.entity().token(), foreign.id(), 1, Map.of(foreign.key(), "x"))),
                ValidationCode.VALIDATION_FAILED);
        assertThat(failure).isInstanceOf(ValidationException.class);
        var issue = Expect.firstIssue(failure);
        assertThat(issue.path()).isEqualTo("fields." + foreign.key());
        assertThat(issue.reason()).isEqualTo(ValidationReason.NOT_AN_EDITABLE_FIELD_OF);
        assertThat(issue.allowed()).as("the editable keys of %s", foreign.entity()).containsExactlyElementsOf(
                foreign.editable());
        assertThat(s.history(foreign.entity(), foreign.id())).hasSize((int) historyBefore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8340")
    @Test
    @DisplayName("SVC-DIG-03: an edit of an issue, a spec, a task or a criterion with a key that belongs to another entity is VALIDATION_FAILED on fields.<key> with the reason NOT_AN_EDITABLE_FIELD_OF and the editable keys of the entity as the allowed values; the row and its history stay")
    void dig03_keyOfAnotherEntity(Scenario s) {
        SaveResult issue = s.newIssue("issue");
        SaveResult spec = s.newSpec("spec");
        SaveResult task = s.newTask("task");
        SaveResult criterion = s.newCriterion("1", "m1", "c1");

        requireRefusedAsAnotherEntitysKey(s, new Foreign(HistoryEntity.ISSUE, issue.id(), "purpose", ISSUE_KEYS));
        requireRefusedAsAnotherEntitysKey(s, new Foreign(HistoryEntity.SPEC, spec.id(), "purpose", SPEC_KEYS));
        requireRefusedAsAnotherEntitysKey(s, new Foreign(HistoryEntity.TASK, task.id(), "summary", TASK_KEYS));
        requireRefusedAsAnotherEntitysKey(s, new Foreign(HistoryEntity.CRITERION, criterion.id(), "title",
                CRITERION_KEYS));

        assertThat(s.issue(issue.id()).version()).isEqualTo(1);
        assertThat(s.spec(spec.id()).version()).isEqualTo(1);
        assertThat(s.task(task.id()).version()).isEqualTo(1);
        assertThat(s.criterion(criterion.id()).version()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8341")
    @Test
    @DisplayName("SVC-DIG-03: a cleared optional field clears the stored value and is in the history ([old, null]) and in before_data as before; a key that is left out is not touched")
    void dig03_clearedAndLeftOutKeys(Scenario s) {
        var fields = s.specFields("spec");
        fields.put("priority", "high");
        fields.put("origin_ref", "https://origin.example/1");
        fields.put("origin_quote", "quoted words");
        SaveResult spec = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, fields));

        SaveResult cleared = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("spec", spec.id(), 1, Map.of("priority", "")));

        assertThat(s.spec(spec.id()).priority()).isNull();
        assertThat(s.changes(cleared.historyId()).entries())
                .containsOnly(Map.entry("priority", new Change("high", null)));
        assertThat(Objects.requireNonNull(s.historyRow(cleared.historyId()).beforeData()).text()).contains("high");
        // the keys that were left out keep their values
        assertThat(s.spec(spec.id()).originRef()).isEqualTo("https://origin.example/1");
        assertThat(s.spec(spec.id()).originQuote()).isEqualTo("quoted words");
        assertThat(s.spec(spec.id()).title()).isEqualTo("spec");

        SaveResult retitled = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("spec", spec.id(), 2, Map.of("title", "spec renamed")));

        assertThat(s.changes(retitled.historyId()).entries()).containsOnlyKeys("title");
        assertThat(s.spec(spec.id()).priority()).isNull();
        assertThat(s.spec(spec.id()).originRef()).isEqualTo("https://origin.example/1");
        assertThat(s.spec(spec.id()).version()).isEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8342")
    @Test
    @DisplayName("SVC-DIG-03: the same clearing of an optional field works for an issue owner, a task and a criterion, and each records [old, null]")
    void dig03_clearingInTheOtherEntities(Scenario s) {
        var issueFields = s.issueFields("owned");
        issueFields.put("owner_actor_id", "codex:owner1");
        SaveResult issue = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, issueFields));
        var taskFields = s.taskFields("task");
        taskFields.put("origin_quote", "words of the origin");
        taskFields.put("origin_ref", "https://origin.example/1");
        SaveResult task = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null, taskFields));
        s.ensureMilestone("m1");
        var criterionFields = s.criterionFields("m1", "c1");
        criterionFields.put("goal_label", "goal one");
        SaveResult criterion = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.create("criterion", s.criterionId("2"), criterionFields));

        SaveResult clearedIssue = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("issue", issue.id(), 1, Map.of("owner_actor_id", " ")));
        SaveResult clearedTask = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("task", task.id(), 1, Map.of("origin_quote", "", "origin_ref", "")));
        SaveResult clearedCriterion = s.bean(SaveService.class).save(Scenario.AUTHOR,
                s.edit("criterion", criterion.id(), 1, Map.of("goal_label", "")));

        assertThat(s.issue(issue.id()).ownerActorId()).isNull();
        assertThat(s.task(task.id()).originQuote()).isNull();
        assertThat(s.task(task.id()).originRef()).isNull();
        assertThat(s.criterion(criterion.id()).goalLabel()).isNull();
        assertThat(s.changes(clearedIssue.historyId()).entries())
                .containsOnly(Map.entry("owner_actor_id", new Change("codex:owner1", null)));
        assertThat(s.changes(clearedTask.historyId()).entries())
                .containsOnly(Map.entry("origin_quote", new Change("words of the origin", null)),
                        Map.entry("origin_ref", new Change("https://origin.example/1", null)));
        assertThat(s.changes(clearedCriterion.historyId()).entries())
                .containsOnly(Map.entry("goal_label", new Change("goal one", null)));
    }
}
