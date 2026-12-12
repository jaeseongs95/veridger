// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.mcp.tool.TestCaseInput;
import org.veridger.mcp.tool.TestRenameInput;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_test_sync}. */
@Component
public class LedgerTestSyncTool implements ToolAdapter {

    private final TestSyncService tests;

    public LedgerTestSyncTool(TestSyncService tests) {
        this.tests = tests;
    }

    @Override
    public String toolName() {
        return "ledger_test_sync";
    }

    @McpTool(name = "ledger_test_sync", description = "tool.ledger_test_sync", generateOutputSchema = true)
    public WriteOutputs.TestSynced sync(
            @McpToolParam(description = "param.test_project_id", required = true) String project_id,
            @McpToolParam(description = "param.test_milestone_id", required = false) String milestone_id,
            @McpToolParam(description = "param.test_milestone", required = false) String milestone,
            @McpToolParam(description = "param.test_cases", required = true) List<TestCaseInput> cases,
            @McpToolParam(description = "param.test_renames", required = false) List<TestRenameInput> renames,
            @McpToolParam(description = "param.test_source_ref", required = false) String source_ref,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.testSynced(tests.sync(_hostAttestation, new TestSyncCommand(operationKey, project_id,
                milestone_id, milestone, TestCaseInput.inputs(cases), TestRenameInput.inputs(renames), source_ref, reason)));
    }
}
