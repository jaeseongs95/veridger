// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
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
@RequiredArgsConstructor
public class LedgerTestCaseSaveTool implements ToolAdapter {

    private final TestSyncService tests;

    @Override
    public String toolName() {
        return "ledger_test_case_save";
    }

    @McpTool(name = "ledger_test_case_save", description = "tool.ledger_test_case_save", generateOutputSchema = true)
    public WriteOutputs.TestCaseSaved saveTestCase(
            @McpToolParam(description = "param.tc_project_id") String project_id,
            @McpToolParam(description = "param.tc_id", required = false) @Nullable String id,
            @McpToolParam(description = "param.save_expected_version", required = false) @Nullable Long expected_version,
            @McpToolParam(description = "param.tc_kind", required = false)
            @CommonCode(group = CodeGroup.TEST_CASE_KIND) @Nullable String kind,
            @McpToolParam(description = "param.tc_title", required = false) @Nullable String title,
            @McpToolParam(description = "param.tc_summary", required = false) @Nullable String summary,
            @McpToolParam(description = "param.tc_purpose", required = false) @Nullable String purpose,
            @McpToolParam(description = "param.tc_preconditions", required = false) @Nullable String preconditions,
            @McpToolParam(description = "param.tc_inputs", required = false) @Nullable String inputs,
            @McpToolParam(description = "param.tc_steps", required = false) @Nullable String steps,
            @McpToolParam(description = "param.tc_expected_result", required = false) @Nullable String expected_result,
            @McpToolParam(description = "param.tc_postconditions", required = false) @Nullable String postconditions,
            @McpToolParam(description = "param.tc_environment", required = false) @Nullable String environment,
            @McpToolParam(description = "param.tc_priority", required = false)
            @Choice(fixed = "", from = TestCasePriority.class) @Nullable String priority,
            @McpToolParam(description = "param.tc_tags", required = false) @Nullable List<String> tags,
            @McpToolParam(description = "param.tc_state", required = false)
            @Choice(from = TestCaseState.class) @Nullable String state,
            @McpToolParam(description = "param.tc_milestone_ids", required = false) @Nullable List<String> milestone_ids,
            @McpToolParam(description = "param.tc_milestones", required = false) @Nullable List<String> milestones,
            @McpToolParam(description = "param.tc_spec_ids", required = false) @Nullable List<String> spec_ids,
            @McpToolParam(description = "param.reason") String reason,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WriteOutputs.testCaseSaved(tests.saveCase(_hostAttestation, new TestCaseSaveCommand(operationKey,
                project_id, id, expected_version, kind, title, summary, purpose, preconditions, inputs, steps, expected_result,
                postconditions, environment, priority, tags, state, milestone_ids, milestones, spec_ids, reason)));
    }
}
