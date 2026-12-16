// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncService;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_test_case_save}. */
@Component
public class LedgerTestCaseSaveTool implements ToolAdapter {

    private final TestSyncService tests;

    public LedgerTestCaseSaveTool(TestSyncService tests) {
        this.tests = tests;
    }

    @Override
    public String toolName() {
        return "ledger_test_case_save";
    }

    @McpTool(name = "ledger_test_case_save", description = "tool.ledger_test_case_save", generateOutputSchema = true)
    public WriteOutputs.TestCaseSaved saveTestCase(
            @McpToolParam(description = "param.tc_project_id", required = true) String project_id,
            @McpToolParam(description = "param.tc_id", required = false) String id,
            @McpToolParam(description = "param.save_expected_version", required = false) Long expected_version,
            @McpToolParam(description = "param.tc_kind", required = false)
            @CommonCode(group = CodeGroup.TEST_CASE_KIND) String kind,
            @McpToolParam(description = "param.tc_title", required = false) String title,
            @McpToolParam(description = "param.tc_purpose", required = false) String purpose,
            @McpToolParam(description = "param.tc_preconditions", required = false) String preconditions,
            @McpToolParam(description = "param.tc_steps", required = false) String steps,
            @McpToolParam(description = "param.tc_expected_result", required = false) String expected_result,
            @McpToolParam(description = "param.tc_priority", required = false)
            @Choice(from = TestCasePriority.class) String priority,
            @McpToolParam(description = "param.tc_test_ref", required = false) String test_ref,
            @McpToolParam(description = "param.tc_framework", required = false) String framework,
            @McpToolParam(description = "param.tc_source_path", required = false) String source_path,
            @McpToolParam(description = "param.tc_tags", required = false) List<String> tags,
            @McpToolParam(description = "param.tc_state", required = false)
            @Choice(from = TestCaseState.class) String state,
            @McpToolParam(description = "param.tc_milestone_ids", required = false) List<String> milestone_ids,
            @McpToolParam(description = "param.tc_milestones", required = false) List<String> milestones,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.testCaseSaved(tests.saveCase(_hostAttestation, new TestCaseSaveCommand(operationKey,
                project_id, id, expected_version, kind, title, purpose, preconditions, steps, expected_result,
                priority, test_ref, framework, source_path, tags, state, milestone_ids, milestones, reason)));
    }
}
