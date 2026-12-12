// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.mcp.tool.TestResultInput;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_test_results}. */
@Component
public class LedgerTestResultsTool implements ToolAdapter {

    private final TestSyncService tests;

    public LedgerTestResultsTool(TestSyncService tests) {
        this.tests = tests;
    }

    @Override
    public String toolName() {
        return "ledger_test_results";
    }

    @McpTool(name = "ledger_test_results", description = "tool.ledger_test_results", generateOutputSchema = true)
    public WriteOutputs.TestResultsRecorded results(
            @McpToolParam(description = "param.test_project_id", required = true) String project_id,
            @McpToolParam(description = "param.test_milestone_id", required = false) String milestone_id,
            @McpToolParam(description = "param.test_milestone", required = false) String milestone,
            @McpToolParam(description = "param.test_run_key", required = false) String run_key,
            @McpToolParam(description = "param.test_environment", required = false) String environment,
            @McpToolParam(description = "param.test_results", required = true) List<TestResultInput> results,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.testResultsRecorded(tests.results(_hostAttestation, new TestResultsCommand(operationKey,
                project_id, milestone_id, milestone, run_key, environment, TestResultInput.inputs(results), reason)));
    }
}
