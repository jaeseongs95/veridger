// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.ListService;
import org.veridger.domain.rule.CriterionState;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_criteria}. */
@Component
public class LedgerCriteriaTool implements ToolAdapter {

    private final ListService lists;

    public LedgerCriteriaTool(ListService lists) {
        this.lists = lists;
    }

    @Override
    public String toolName() {
        return "ledger_criteria";
    }

    @McpTool(name = "ledger_criteria", description = "tool.ledger_criteria", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.CriterionRow> criteria(
            @McpToolParam(description = "param.project", required = true) String project,
            @McpToolParam(description = "param.criterion_state", required = false)
            @Choice(from = CriterionState.class) String state,
            @McpToolParam(description = "param.milestone", required = false) String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) String milestone_id,
            @McpToolParam(description = "param.max_rows", required = false) Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) String cursor) {
        return ReadOutputs.page(lists.criteria(new ListService.CriteriaQuery(project, state, milestone, max_rows,
                cursor, false, milestone_id)), ReadOutputs::criterionRow);
    }
}
