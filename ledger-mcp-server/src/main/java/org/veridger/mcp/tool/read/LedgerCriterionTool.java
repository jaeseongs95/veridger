// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.DetailService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_criterion}. */
@Component
public class LedgerCriterionTool implements ToolAdapter {

    private final DetailService detail;

    public LedgerCriterionTool(DetailService detail) {
        this.detail = detail;
    }

    @Override
    public String toolName() {
        return "ledger_criterion";
    }

    @McpTool(name = "ledger_criterion", description = "tool.ledger_criterion", generateOutputSchema = true)
    public ReadOutputs.Criterion criterion(
            @McpToolParam(description = "param.criterion_id", required = true) String id) {
        return ReadOutputs.criterion(detail.criterion(id));
    }
}
