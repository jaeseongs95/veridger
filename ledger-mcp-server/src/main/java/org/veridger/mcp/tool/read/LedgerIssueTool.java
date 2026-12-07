// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.VerifiedDetailService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_issue}. */
@Component
public class LedgerIssueTool implements ToolAdapter {

    private final VerifiedDetailService detail;

    public LedgerIssueTool(VerifiedDetailService detail) {
        this.detail = detail;
    }

    @Override
    public String toolName() {
        return "ledger_issue";
    }

    @McpTool(name = "ledger_issue", description = "tool.ledger_issue", generateOutputSchema = true)
    public ReadOutputs.Issue issue(@McpToolParam(description = "param.issue_id", required = true) String id) {
        return ReadOutputs.issue(detail.issue(id));
    }
}
