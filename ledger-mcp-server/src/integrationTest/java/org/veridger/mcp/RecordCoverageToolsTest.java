// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.veridger.mcp.support.TestCaseCalls.create;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.tests.RecordChecks;
import org.veridger.application.write.ConsolePurposeService;
import org.veridger.database.repository.PurposeRepository;
import org.veridger.domain.rule.PurposeAction;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.TestCaseCalls;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.WriteOutputs;
import org.veridger.testing.TestOwners;
import tools.jackson.databind.JsonNode;

/**
 * What an agent reads of the coverage of the records and of the purposes with {@code ledger_tests}: the same reading as the coverage
 * page, and nothing of a project that the session may not read.
 */
@VeridgerKind("INT")
@McpServerTest
class RecordCoverageToolsTest {

    private static final String MILESTONE = "Coverage";

    private static JsonNode batch(McpSession session, Map<String, Object> operation) {
        Map<String, Object> call = Calls.write(Scenario.AUTHOR, "ops", List.of(operation));
        call.remove("reason");
        return session.ok("ledger_batch", call, JsonNode.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10394")
    @Test
    @DisplayName("ledger_tests view=coverage answers the standings and counts that the coverage page reads, view=purposes where a "
            + "confirmed purpose stands by its end-to-end case, and a session without read in the project is refused")
    void theCoverageOverMcpIsTheCoverageOfTheLedger(McpSession session, Scenario scenario) {
        String project = scenario.projectId();
        TestCaseCalls.enable(scenario);
        TestCaseCalls.milestone(scenario, MILESTONE);
        String flow = create(session, project, "E2E", "pay flow", "milestones", List.of(MILESTONE));
        Map<String, Object> proposal = new LinkedHashMap<>(Map.of("op", "purpose", "project_id", project, "action", "propose",
                "purpose_text", "Buyers pay", "reason", Scenario.REASON));
        String purpose = batch(session, proposal).path("results").get(0).path("id").asString();
        batch(session, Map.of("op", "test_link", "project_id", project, "entity", "purpose", "id", purpose, "action", "add",
                "kind", "CASE", "pattern", flow, "reason", Scenario.REASON));
        session.ok("ledger_test_results", Calls.write(Scenario.AUTHOR, "project_id", project, "milestone", MILESTONE,
                "results", List.of(TestCaseCalls.result(flow, "PASS"))), WriteOutputs.TestResultsRecorded.class);

        List<TestOutputs.RecordKind> read = Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project,
                "view", "coverage"), TestOutputs.Tests.class).recordCoverage());
        RecordChecks.Coverage ledger = scenario.bean(RecordChecks.class).project(project);
        assertThat(read).extracting(TestOutputs.RecordKind::kind)
                .containsExactlyElementsOf(ledger.kinds().stream().map(k -> k.kind().token()).toList());
        for (int i = 0; i < read.size(); i++) {
            Map<String, Integer> counts = new LinkedHashMap<>();
            ledger.kinds().get(i).counts().forEach((standing, n) -> counts.put(standing.name(), n));
            assertThat(read.get(i).counts()).isEqualTo(counts);
        }
        assertThat(read).filteredOn(k -> "purpose".equals(k.kind())).singleElement()
                .satisfies(k -> assertThat(k.records()).extracting(TestOutputs.RecordRow::id, TestOutputs.RecordRow::standing)
                        .containsExactly(tuple(purpose, "CONFIRMED_UNSPLIT")));

        long version = scenario.bean(PurposeRepository.class).find(purpose).orElseThrow().version();
        scenario.bean(ConsolePurposeService.class).decide(TestOwners.OWNER, project, purpose, PurposeAction.CONFIRM, version,
                Calls.freshKey());
        List<TestOutputs.Purpose> purposes = Objects.requireNonNull(session.ok("ledger_tests", Map.of("project", project,
                "view", "purposes", "milestone", MILESTONE), TestOutputs.Tests.class).purposes());
        assertThat(purposes).singleElement().satisfies(p -> {
            assertThat(p.state()).isEqualTo("CONFIRMED");
            assertThat(p.standing()).isEqualTo("CHECKED");
            assertThat(p.endToEnd()).extracting(TestOutputs.PurposeCase::caseId).containsExactly(flow);
        });

        // a session that may sync tests but not read the project
        String outsider = scenario.actorWith("coverage-outsider", "test_sync");
        assertThat(session.failed("ledger_tests", Map.of("project", project, "view", "coverage", "_hostAttestation", outsider))
                .code()).isEqualTo("SESSION_NOT_GRANTED");
    }
}
