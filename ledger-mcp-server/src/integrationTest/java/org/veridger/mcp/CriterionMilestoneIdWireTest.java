// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SchemaView;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.WriteOutputs;

/**
 * Verifies that {@code ledger_criterion_save} exposes {@code milestone_id} in its closed MCP input schema and wires it
 * cleanly for create, edit/move, and mismatch rejection over the live MCP server transport.
 */
@VeridgerKind("INT")
@McpServerTest
class CriterionMilestoneIdWireTest {

    private static String milestoneId(MilestoneService milestones, String projectId, String name) {
        return milestones.list(projectId, true).stream()
                .filter(m -> name.equals(m.name()))
                .findFirst().orElseThrow()
                .id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0909")
    @Test
    @DisplayName("ledger_criterion_save exposes milestone_id in its input schema and supports create, move, and mismatch rejection")
    void criterionSaveSupportsMilestoneIdOverMcpWire(McpSession session, Scenario scenario) {
        SchemaView schema = SchemaView.of(session.mapper(), session.tool("ledger_criterion_save").inputSchema());
        assertThat(schema.propertyNames()).contains("milestone_id");
        assertThat(schema.at("milestone_id").orElseThrow().description()).contains("ledger_projects(include_milestones=true)");

        MilestoneService milestones = scenario.bean(MilestoneService.class);
        milestones.add(scenario.projectId(), "M1", "First milestone");
        String m1Id = milestoneId(milestones, scenario.projectId(), "M1");
        milestones.add(scenario.projectId(), "M2", "Second milestone");
        String m2Id = milestoneId(milestones, scenario.projectId(), "M2");

        String criterionId = scenario.code() + "-C-MSID-01";
        WriteOutputs.Saved created = session.ok("ledger_criterion_save",
                Args.of()
                        .with("project_id", scenario.projectId())
                        .with("id", criterionId)
                        .with("milestone_id", m1Id)
                        .with("code", "MSID-01")
                        .with("criterion_text", "Created strictly by milestone_id")
                        .with("reason", Scenario.REASON)
                        .with("operationKey", Calls.freshKey())
                        .with("_hostAttestation", Scenario.AUTHOR),
                WriteOutputs.Saved.class);
        assertThat(created.version()).isEqualTo(1L);

        ReadOutputs.Criterion readCreated = session.ok("ledger_criterion",
                Map.of("id", criterionId), ReadOutputs.Criterion.class);
        assertThat(readCreated.milestoneId()).isEqualTo(m1Id);
        assertThat(readCreated.milestone()).isEqualTo("M1");

        // Move criterion to M2 using milestone_id alone
        WriteOutputs.Saved moved = session.ok("ledger_criterion_save",
                Args.of()
                        .with("id", criterionId)
                        .with("milestone_id", m2Id)
                        .with("expected_version", 1L)
                        .with("reason", Scenario.REASON)
                        .with("operationKey", Calls.freshKey())
                        .with("_hostAttestation", Scenario.AUTHOR),
                WriteOutputs.Saved.class);
        assertThat(moved.version()).isEqualTo(2L);

        ReadOutputs.Criterion readMoved = session.ok("ledger_criterion",
                Map.of("id", criterionId), ReadOutputs.Criterion.class);
        assertThat(readMoved.milestoneId()).isEqualTo(m2Id);
        assertThat(readMoved.milestone()).isEqualTo("M2");

        // Passing conflicting milestone name and milestone_id fails with VALIDATION_FAILED
        ToolError mismatch = session.failed("ledger_criterion_save",
                Args.of()
                        .with("id", criterionId)
                        .with("milestone", "M1")
                        .with("milestone_id", m2Id)
                        .with("expected_version", 2L)
                        .with("reason", Scenario.REASON)
                        .with("operationKey", Calls.freshKey())
                        .with("_hostAttestation", Scenario.AUTHOR));
        assertThat(mismatch.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(mismatch.issues()).extracting(ToolError.Issue::path).containsAnyOf("milestone_id", "milestone");
        assertThat(session.ok("ledger_criterion", Map.of("id", criterionId), ReadOutputs.Criterion.class).version())
                .isEqualTo(2L);
    }
}
