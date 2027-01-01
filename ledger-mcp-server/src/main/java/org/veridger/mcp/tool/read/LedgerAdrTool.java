// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpDetailReadService;
import org.veridger.mcp.tool.AdrOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_adr}. */
@Component
@RequiredArgsConstructor
public class LedgerAdrTool implements ToolAdapter {

    private final McpDetailReadService reads;

    @Override
    public String toolName() {
        return "ledger_adr";
    }

    @McpTool(name = "ledger_adr", description = "tool.ledger_adr", generateOutputSchema = true)
    public AdrOutputs.Adr adr(
            @McpToolParam(description = "param.adr_read_id") String id,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return AdrOutputs.adr(reads.adr(_hostAttestation, id));
    }
}
