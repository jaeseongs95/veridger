// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.AdrReadService;
import org.veridger.mcp.tool.AdrOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_adr}. */
@Component
public class LedgerAdrTool implements ToolAdapter {

    private final AdrReadService adrs;

    public LedgerAdrTool(AdrReadService adrs) {
        this.adrs = adrs;
    }

    @Override
    public String toolName() {
        return "ledger_adr";
    }

    @McpTool(name = "ledger_adr", description = "tool.ledger_adr", generateOutputSchema = true)
    public AdrOutputs.Adr adr(@McpToolParam(description = "param.adr_read_id", required = true) String id) {
        return AdrOutputs.adr(adrs.detail(id));
    }
}
