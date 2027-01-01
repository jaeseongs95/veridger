// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.application.read.TestReadService;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestView;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.TestOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_tests}: project-owned test cases, runs, gaps, and scopes. */
@Component
@RequiredArgsConstructor
public class LedgerTestsTool implements ToolAdapter {

    private final McpCatalogReadService reads;

    @Override
    public String toolName() {
        return "ledger_tests";
    }

    @McpTool(name = "ledger_tests", description = "tool.ledger_tests", generateOutputSchema = true)
    public TestOutputs.Tests tests(
            @McpToolParam(description = "param.test_project_id") String project,
            @McpToolParam(description = "param.test_view", required = false)
            @Choice(from = TestView.class) @Nullable String view,
            @McpToolParam(description = "param.test_milestone_id", required = false) @Nullable String milestone_id,
            @McpToolParam(description = "param.test_milestone", required = false) @Nullable String milestone,
            @McpToolParam(description = "param.test_view_id", required = false) @Nullable String id,
            @McpToolParam(description = "param.tc_kind_filter", required = false)
            @CommonCode(group = CodeGroup.TEST_CASE_KIND) @Nullable String kind,
            @McpToolParam(description = "param.tc_state_filter", required = false)
            @Choice(from = TestCaseState.class) @Nullable String state,
            @McpToolParam(description = "param.tc_priority_filter", required = false)
            @Choice(from = TestCasePriority.class) @Nullable String priority,
            @McpToolParam(description = "param.tc_spec_filter", required = false) @Nullable String spec_id,
            @McpToolParam(description = "param.tc_tag_filter", required = false) @Nullable String tag,
            @McpToolParam(description = "param.tc_without_test", required = false) @Nullable Boolean without_test,
            @McpToolParam(description = "param.tc_unlinked", required = false) @Nullable Boolean unlinked,
            @McpToolParam(description = "param.test_contains", required = false) @Nullable String contains,
            @McpToolParam(description = "param.test_unmet_only", required = false) @Nullable Boolean unmet_only,
            @McpToolParam(description = "param.max_rows", required = false) @Nullable Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) @Nullable String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return TestOutputs.of(reads.tests(_hostAttestation, new TestReadService.Query(project, milestone_id, milestone,
                view, id, kind, state, priority, spec_id, tag, without_test, contains, unmet_only, max_rows,
                cursor, unlinked)));
    }
}
