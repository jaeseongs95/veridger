// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.system.purpose.Session.operation;
import static org.veridger.system.purpose.Session.with;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import org.veridger.system.purpose.Owner.Input;
import tools.jackson.databind.JsonNode;

/** Work is reported as done with the evidence that shows it, and in no other way. */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.COMPLETION)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class CompletionPurposeTest {

    private static final String SHOP = "completion_shop";
    /** A project whose owner asks for no check before work is reported as done. */
    private static final String SKETCHES = "sketches";
    @AutoClose
    private final Ledger ledger;

    CompletionPurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
    }

    @BeforeAll
    void addProjects() {
        ledger.project(SHOP, Map.of());
        ledger.project(SKETCHES, Map.of());
        ledger.withoutChecks(SKETCHES);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0044")
    @ParameterizedTest
    @EnumSource
    @DisplayName("work with evidence and a passing check is reported as done, and the evidence can be opened")
    void workWithEvidenceIsDone(Unit unit) {
        Session agent = agent();
        String record = agent.creates(unit);
        String evidence = agent.signedEvidence();
        agent.checks(unit, record, "PASS");

        agent.delivers(unit, record, Map.of("attachment_id", evidence)).data();

        JsonNode shown = agent.reads(unit, record);
        assertThat(shown.path(unit == Unit.TASK ? "state" : "status").asString()).isEqualTo(unit.reported());
        assertThat(shown.path(unit == Unit.ISSUE ? "resolved_by" : "completed_by").asString()).isEqualTo(agent.author());
        assertThat(shown.path("deliverables").get(0).path("attachment_id").asString()).isEqualTo(evidence);
        JsonNode opened = agent.does("artifact_read", Map.of("attachmentId", evidence, "seq", 0));
        assertThat(opened.path("fileName").asString()).isEqualTo("evidence.txt");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0045")
    @ParameterizedTest
    @EnumSource
    @DisplayName("work without evidence is not done, whichever tool reports it")
    void workWithoutEvidenceIsNotDone(Unit unit) {
        Session agent = agent();
        String record = agent.creates(unit);
        String before = agent.state(record);
        agent.checks(unit, record, "PASS");

        agent.moves(unit, record, unit.reported(), Map.of()).refusal();
        agent.moves(unit, record, unit.reported(), Map.of("evidence_uri", "https://example.com/build/1")).refusal();
        agent.delivers(unit, record, Map.of()).refusal();
        agent.delivers(unit, record, Map.of("mark_done", false)).refusal();
        agent.batch(List.of(operation("record_deliverable", agent.deliverable(unit, record)))).refusal();
        agent.batch(List.of(operation("transition", agent.transition(unit, record, unit.reported())))).refusal();

        assertThat(agent.state(record)).isEqualTo(before);
        assertThat(agent.reads(unit, record).path("deliverables")).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0046")
    @ParameterizedTest
    @EnumSource
    @DisplayName("a file that was never sent to its end is no evidence, and neither is the file of another session")
    void onlyAFinishedFileOfOnesOwnIsEvidence(Unit unit) {
        Session agent = agent();
        String record = agent.creates(unit);
        String before = agent.state(record);
        agent.checks(unit, record, "PASS");

        for (String notEvidence : List.of(agent.unfinishedEvidence(), agent().evidence("Another cart"), UUID.randomUUID().toString())) {
            Map<String, String> attached = Map.of("attachment_id", notEvidence);
            agent.delivers(unit, record, attached).refusal();
            agent.moves(unit, record, unit.reported(), attached).refusal();
            agent.batch(List.of(operation("record_deliverable", with(agent.deliverable(unit, record), attached)))).refusal();
        }

        assertThat(agent.state(record)).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0047")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("an issue or a task whose work nobody checked is not done")
    void uncheckedWorkIsNotDone(Unit unit) {
        Session agent = agent();
        String record = agent.creates(unit);

        assertNotDone(agent, unit, record);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0048")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("a failed check keeps the work open, also when an earlier check passed")
    void failedCheckKeepsTheWorkOpen(Unit unit) {
        Session agent = agent();
        String record = agent.creates(unit);
        agent.checks(unit, record, "FAIL");
        assertNotDone(agent, unit, record);

        agent.checks(unit, record, "PASS");
        agent.checks(unit, record, "FAIL");
        assertNotDone(agent, unit, record);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0049")
    @Test
    @DisplayName("a check with a failed item cannot be recorded as passed")
    void aFailedItemIsNoPass() {
        Session agent = agent();
        String task = agent.creates(Unit.TASK);

        agent.ask("ledger_record_verification", with(agent.check(Unit.TASK, task, "PASS"),
                Map.of("items", List.of(Session.checkItem("PASS"), Session.checkItem("FAIL"))))).refusal();

        assertNotDone(agent, Unit.TASK, task);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0050")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("a check that was taken back no longer counts")
    void aRetractedCheckDoesNotCount(Unit unit) {
        Session agent = agent();
        String record = agent.creates(unit);
        long check = agent.checks(unit, record, "PASS");

        agent.does("ledger_correct", Map.of("history_id", check, "reason", "The wrong cart was opened"));

        assertNotDone(agent, unit, record);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0051")
    @Test
    @DisplayName("a check that is taken back in the same batch as the report does not count")
    void aCheckRetractedInTheBatchDoesNotCount() {
        Session agent = agent();
        String task = agent.creates(Unit.TASK);
        long check = agent.checks(Unit.TASK, task, "PASS");
        String evidence = agent.evidence("The total of the cart is 90");

        String refusal = agent.batch(List.of(operation("correct", Map.of("history_id", check)),
                operation("record_deliverable", with(agent.deliverable(Unit.TASK, task), Map.of("attachment_id", evidence))))).refusal();

        assertThat(refusal).isEqualTo("VERIFICATION_REQUIRED");
        assertNotReported(agent, Unit.TASK, task);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0052")
    @Test
    @DisplayName("the check of other work does not count")
    void theCheckOfOtherWorkDoesNotCount() {
        Session agent = agent();
        String checked = agent.creates(Unit.TASK);
        String unchecked = agent.creates(Unit.TASK);
        agent.checks(Unit.TASK, checked, "PASS");

        assertNotDone(agent, Unit.TASK, unchecked);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0053")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("work that a reviewer sent back needs a new check")
    void returnedWorkNeedsANewCheck(Unit unit) {
        Session agent = agent();
        Session reviewer = ledger.session(SHOP, Ledger.REVIEW);
        String record = agent.creates(unit);
        agent.finishes(unit, record);
        reviewer.reviews(unit, record, unit.working(), reviewer.evidence("The total is still 100")).data();

        String refusal = agent.moves(unit, record, unit.reported(), Map.of("attachment_id", agent.evidence("It is 90"))).refusal();
        assertThat(refusal).isEqualTo("VERIFICATION_REQUIRED");
        assertThat(agent.state(record)).isEqualTo(unit.working());

        agent.finishes(unit, record);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0054")
    @Test
    @DisplayName("only the owner completes work without a check, and the work says so with the reason of the owner")
    void onlyTheOwnerGoesWithoutACheck() {
        Session agent = agent();
        String task = agent.creates(Unit.TASK);
        String reason = "The cart cannot be opened on this machine";

        agent.delivers(Unit.TASK, task, Map.of("attachment_id", agent.evidence("The change of the total"),
                "verification_waived_reason", reason)).refusal();
        agent.moves(Unit.TASK, task, "COMPLETED", Map.of("attachment_id", agent.evidence("The change of the total"),
                "verification_waived_reason", reason)).refusal();
        assertNotDone(agent, Unit.TASK, task);

        ledger.owner().completes(task, agent.version(task), List.of(new Input("verificationWaivedReason", reason)));

        JsonNode waiver = agent.reads(Unit.TASK, task).path("verification").path("waivers").get(0);
        assertThat(waiver.path("reason").asString()).isEqualTo(reason);
        assertThat(waiver.path("waived_by").asString()).isEqualTo("user:owner");
        assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0117")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("a deliverable that was recorded before reports its work as done once the work was checked, and not before")
    void aRecordedDeliverableReportsTheWork(Unit unit) {
        Session agent = agent();
        String record = agent.creates(unit);
        Map<String, Object> deliverable = with(agent.deliverable(unit, record), Map.of("attachment_id",
                agent.evidence("The change of the total")));
        agent.ask("ledger_record_deliverable", with(deliverable, Map.of("mark_done", false))).data();

        assertThat(agent.ask("ledger_record_deliverable", with(deliverable, Map.of("expected_version", agent.version(record)))).refusal())
                .isEqualTo("VERIFICATION_REQUIRED");
        assertNotReported(agent, unit, record);

        agent.checks(unit, record, "PASS");
        agent.ask("ledger_record_deliverable", with(deliverable, Map.of("expected_version", agent.version(record)))).data();
        assertThat(agent.state(record)).isEqualTo(unit.reported());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0055")
    @ParameterizedTest
    @EnumSource(names = {"ISSUE", "TASK"})
    @DisplayName("a batch with one refused report does none of its operations")
    void aRefusedReportUndoesItsBatch(Unit unit) {
        Session agent = agent();
        String checked = agent.creates(unit);
        String unchecked = agent.creates(unit);
        agent.checks(unit, checked, "PASS");
        String evidence = agent.evidence("The total of both carts is 90");

        String refusal = agent.batch(Stream.of(checked, unchecked).map(record -> operation("record_deliverable",
                with(agent.deliverable(unit, record), Map.of("attachment_id", evidence)))).toList()).refusal();

        assertThat(refusal).isEqualTo("VERIFICATION_REQUIRED");
        assertNotReported(agent, unit, checked);
        assertNotReported(agent, unit, unchecked);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0056")
    @Test
    @DisplayName("a detour through a project that asks for no check does not make work done")
    void aDetourThroughAnotherProjectIsNoWayAround() {
        Session agent = agent();
        ledger.grant(agent, SKETCHES, Ledger.WORK);
        String task = agent.createsNamedTask("unchecked-total");
        assertNotDone(agent, Unit.TASK, task);

        agent.takesTask(task, SKETCHES).data();
        agent.delivers(Unit.TASK, task, Map.of("attachment_id", agent.evidence("The change of the total"))).data();
        assertThat(agent.takesTask(task, SHOP).refusal()).isEqualTo("PROJECT_MOVE_FORBIDDEN");

        assertThat(agent.projectOf(task)).isEqualTo(SKETCHES);
        assertThat(agent.state(task)).isEqualTo(Unit.TASK.reported());
    }

    /** Neither the deliverable nor the change of state reports the work as done, alone or in a batch, for want of a check. */
    private static void assertNotDone(Session agent, Unit unit, String record) {
        Map<String, String> evidence = Map.of("attachment_id", agent.evidence("The change of the total"));
        assertThat(agent.delivers(unit, record, evidence).refusal()).isEqualTo("VERIFICATION_REQUIRED");
        assertThat(agent.batch(List.of(operation("record_deliverable", with(agent.deliverable(unit, record), evidence)))).refusal())
                .isEqualTo("VERIFICATION_REQUIRED");
        assertNotReported(agent, unit, record);
        agent.delivers(unit, record, with(evidence, Map.of("mark_done", false))).data();
        assertThat(agent.moves(unit, record, unit.reported(), evidence).refusal()).isEqualTo("VERIFICATION_REQUIRED");
        assertNotReported(agent, unit, record);
    }

    private static void assertNotReported(Session agent, Unit unit, String record) {
        assertThat(agent.state(record)).isNotEqualTo(unit.reported());
    }

    private Session agent() {
        return ledger.session(SHOP, Ledger.WORK);
    }
}
