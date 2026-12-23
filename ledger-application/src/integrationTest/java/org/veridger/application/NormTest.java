// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.apptest.Refusals.refusal;
import org.veridger.testing.TestOwners;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.history.Change;
import org.veridger.application.history.ChangeSet;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;

/** SVC-NORM-01 to SVC-NORM-05: an empty string is NULL or refused, never stored (SVC-NORM-04 is in the receipt test). */
@VeridgerKind("INT")
@LedgerServiceTest
class NormTest {

    /** An operation that gives optional fields as blank; the SQL counts the rows that hold NULL in all of them. */
    record Blank(String name, Function<Scenario, String> write, BiFunction<Scenario, String, Long> countNullRows) {
        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Blank> blankOptionalFields() {
        return Stream.of(
                new Blank("issue owner_actor_id", s -> {
                    var fields = s.issueFields("i");
                    fields.put("owner_actor_id", "  ");
                    s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("issue", null, fields));
                    return s.projectId();
                }, (s, param) -> s.ctx().jdbc()
                        .sql("SELECT COUNT(*) FROM issue WHERE project_id = ? AND owner_actor_id IS NULL")
                        .param(param).query(Long.class).single()),
                new Blank("spec parent_id, priority, owner, origin_ref, origin_quote", s -> {
                    var fields = s.specFields("sp");
                    fields.put("parent_id", " ");
                    fields.put("priority", "");
                    fields.put("owner_actor_id", " ");
                    fields.put("origin_ref", "");
                    fields.put("origin_quote", "  ");
                    s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("spec", null, fields));
                    return s.projectId();
                }, (s, param) -> s.ctx().jdbc()
                        .sql("SELECT COUNT(*) FROM spec WHERE project_id = ? AND parent_id IS NULL AND priority IS NULL "
                                + "AND owner_actor_id IS NULL AND origin_ref IS NULL AND origin_quote IS NULL")
                        .param(param).query(Long.class).single()),
                new Blank("task owner, origin_ref, origin_quote", s -> {
                    var fields = s.taskFields("t");
                    fields.put("owner_actor_id", "");
                    fields.put("origin_ref", "   ");
                    fields.put("origin_quote", "");
                    s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null, fields));
                    return s.projectId();
                }, (s, param) -> s.ctx().jdbc()
                        .sql("SELECT COUNT(*) FROM task WHERE project_id = ? AND owner_actor_id IS NULL "
                                + "AND origin_ref IS NULL AND origin_quote IS NULL")
                        .param(param).query(Long.class).single()),
                new Blank("criterion goal_label", s -> {
                    s.ensureMilestone("r");
                    var fields = s.criterionFields("r", "c");
                    fields.put("goal_label", " ");
                    s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("criterion", s.criterionId("1"), fields));
                    return s.projectId();
                }, (s, param) -> s.ctx().jdbc()
                        .sql("SELECT COUNT(*) FROM milestone_criterion WHERE project_id = ? AND goal_label IS NULL")
                        .param(param).query(Long.class).single()),
                new Blank("case evidence and source_quote", s -> {
                    SaveResult i = s.newIssue("i");
                    s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordCaseCommand(Scenario.uuid(),
                            i.id(), "seen", Scenario.REASON, " ", "", null)));
                    return i.id();
                }, (s, param) -> s.ctx().jdbc()
                        .sql("SELECT COUNT(*) FROM issue_case WHERE issue_id = ? AND evidence IS NULL AND source_quote IS NULL")
                        .param(param).query(Long.class).single()),
                new Blank("deliverable location and check_ref", s -> {
                    SaveResult i = s.newIssue("i");
                    s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                            s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", i.id(), "code_change",
                                    Scenario.ref('a'), Scenario.REASON, "  ", "Deliverable summary", "", "", "", null)));
                    return i.id();
                }, (s, param) -> s.ctx().jdbc()
                        .sql("SELECT COUNT(*) FROM deliverable WHERE target_entity = 'ISSUE' AND target_id = ? "
                                + "AND location IS NULL AND check_ref IS NULL AND check_result IS NULL")
                        .param(param).query(Long.class).single()),
                new Blank("transition evidence_sha256 and merged_into", s -> {
                    SaveResult i = s.newIssue("i");
                    s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(),
                            "issue", i.id(), 1L, "DISPUTED", Scenario.REASON, Scenario.EVIDENCE, " ", " ",
                            s.archivedAttachment(Scenario.AUTHOR)));
                    return i.id();
                }, (s, param) -> s.ctx().jdbc()
                        .sql("SELECT COUNT(*) FROM history WHERE entity = 'ISSUE' AND entity_id = ? AND op = 'TRANSITION' "
                                + "AND evidence_sha256 IS NULL")
                        .param(param).query(Long.class).single()),
                new Blank("grant note", s -> {
                    s.bean(GrantService.class).grant(new GrantService.GrantCommand("claude:note", s.projectId(),
                            List.of("issue_create"), null, "   "), TestOwners.OWNER);
                    return "claude:note";
                }, (s, param) -> s.ctx().jdbc()
                        .sql("SELECT COUNT(*) FROM session_grant WHERE author_id = ? AND note IS NULL")
                        .param(param).query(Long.class).single()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8381")
    @ParameterizedTest
    @MethodSource("blankOptionalFields")
    @DisplayName("SVC-NORM-01: a blank optional field is stored as NULL")
    void norm01_blankOptionalsBecomeNull(Blank blank, Scenario s) {
        String parameter = blank.write().apply(s);
        assertThat(blank.countNullRows().apply(s, parameter)).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8382")
    @Test
    @DisplayName("SVC-NORM-01: a blank check_ref with a check_result is a validation failure")
    void norm01_resultNeedsAReference(Scenario s) {
        SaveResult i = s.newIssue("i");
        ValidationException e = (ValidationException) Expect.failure(() -> s.bean(RecordDeliverableService.class)
                .recordDeliverable(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", i.id(),
                        "code_change", Scenario.ref('a'), Scenario.REASON, "repo/e2e", "Deliverable summary", "   ",
                        "passed", null, null))), ValidationCode.VALIDATION_FAILED);
        assertThat(e).satisfies(refusal("check_ref", ValidationReason.REQUIRED_WHEN_SET, "check_result"));
    }

    /** A required field given blank: the write fails with this code and names this path. */
    record Required(String name, Consumer<Scenario> write, ErrorCode code, String path,
            ValidationReason reason) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static Map<String, String> with(Map<String, String> fields, String key, String value) {
        Map<String, String> copy = new LinkedHashMap<>(fields);
        copy.put(key, value);
        return copy;
    }

    static Stream<Required> blankRequiredFields() {
        return Stream.of(
                new Required("issue title", s -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                        s.create("issue", null, with(s.issueFields("i"), "title", "  "))),
                        ValidationCode.VALIDATION_FAILED, "title", ValidationReason.REQUIRED),
                new Required("spec title", s -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                        s.create("spec", null, with(s.specFields("sp"), "title", "  "))),
                        ValidationCode.VALIDATION_FAILED, "title", ValidationReason.REQUIRED),
                new Required("criterion milestone", s -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                        s.create("criterion", s.criterionId("1"),
                                with(s.criterionFields("r", "c"), "milestone", ""))),
                        ValidationCode.VALIDATION_FAILED, "milestone_name", ValidationReason.REQUIRED),
                new Required("criterion code", s -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                        s.create("criterion", s.criterionId("1"), with(s.criterionFields("r", "c"), "code", " "))),
                        ValidationCode.VALIDATION_FAILED, "criterion_code", ValidationReason.REQUIRED),
                new Required("case observation", s -> s.bean(RecordCaseService.class).recordCase(Scenario.AUTHOR,
                        new RecordCaseCommand(Scenario.uuid(), s.newIssue("i").id(), "   ", Scenario.REASON, null, null,
                                null)), ValidationCode.VALIDATION_FAILED, "observation", ValidationReason.REQUIRED),
                new Required("deliverable ref", s -> s.bean(RecordDeliverableService.class).recordDeliverable(
                        Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", s.newIssue("i").id(),
                                "code_change", "   ", Scenario.REASON, null, "Deliverable summary", null, null, null,
                                null))),
                        ValidationCode.VALIDATION_FAILED, "deliverable_ref", ValidationReason.REQUIRED),
                new Required("deliverable summary", s -> s.bean(RecordDeliverableService.class).recordDeliverable(
                        Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR, new RecordDeliverableCommand(Scenario.uuid(), "issue", s.newIssue("i").id(),
                                "code_change", Scenario.ref('a'), Scenario.REASON, null, "   ", null, null, null,
                                null))),
                        ValidationCode.VALIDATION_FAILED, "deliverable_summary", ValidationReason.REQUIRED),
                new Required("reason", s -> s.bean(SaveService.class).save(Scenario.AUTHOR,
                        new SaveCommand(Scenario.uuid(), "issue", null, 0L, Fields.of(s.issueFields("i")),
                                "          ")), ValidationCode.REASON_INVALID, "reason", ValidationReason.MUST_BE_CHARS_RANGE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8383")
    @ParameterizedTest
    @MethodSource("blankRequiredFields")
    @DisplayName("SVC-NORM-02 / SVC-CAS-03: a blank required field is refused and named; long descriptive texts that may be empty follow")
    void norm02_blankRequiredFields(Required required, Scenario s) {
        LedgerException e = Expect.failure(() -> required.write().accept(s), required.code());
        assertThat(Expect.firstIssue(e).path()).isEqualTo(required.path());
        assertThat(Expect.firstIssue(e).reason()).isEqualTo(required.reason());
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM issue_case WHERE issue_id IN (SELECT id FROM issue "
                + "WHERE project_id = ?)").param(s.projectId()).query(Long.class).single()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8384")
    @Test
    @DisplayName("SVC-NORM-03: a blank evidence_uri equals none")
    void norm03_blankEvidence(Scenario s) {
        SaveResult i = s.resolvedIssue("i");
        Expect.fails(() -> s.bean(ReviewService.class).review(Scenario.REVIEWER, s.withEvidence(Scenario.REVIEWER, new TransitionCommand(
                Scenario.uuid(), "issue", i.id(), 2L, "VERIFIED", Scenario.REASON, "   ", null, null))),
                TransitionCode.EVIDENCE_REQUIRED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8385")
    @Test
    @DisplayName("SVC-NORM-05: setting an optional field to blank clears it and the history records [old, null]")
    void norm05_clearing(Scenario s) {
        var fields = s.taskFields("t");
        fields.put("origin_ref", "https://origin.example/1");
        SaveResult t = s.bean(SaveService.class).save(Scenario.AUTHOR, s.create("task", null, fields));
        SaveResult edited = s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("task", t.id(), 1,
                Map.of("origin_ref", "")));
        assertThat(s.task(t.id()).originRef()).isNull();
        ChangeSet changes = s.bean(LedgerJson.class).read(s.historyRow(edited.historyId()).changes(),
                ChangeSet.class);
        assertThat(changes.entries()).containsExactly(Map.entry("origin_ref",
                new Change("https://origin.example/1", null)));
        assertThat(s.history(HistoryEntity.TASK, t.id()).get(1).op()).isEqualTo(HistoryOp.EDIT);
    }
}
