// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.VerifiedDetailService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_spec}. */
@Component
public class LedgerSpecTool implements ToolAdapter {

    private final VerifiedDetailService detail;

    public LedgerSpecTool(VerifiedDetailService detail) {
        this.detail = detail;
    }

    @Override
    public String toolName() {
        return "ledger_spec";
    }

    @McpTool(name = "ledger_spec", description = "tool.ledger_spec", generateOutputSchema = true)
    public ReadOutputs.Spec spec(@McpToolParam(description = "param.spec_id", required = true) String id) {
        return ReadOutputs.spec(detail.spec(id));
    }
}
