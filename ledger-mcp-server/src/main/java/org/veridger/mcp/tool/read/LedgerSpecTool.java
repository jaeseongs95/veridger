// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpDetailReadService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_spec}. */
@Component
@RequiredArgsConstructor
public class LedgerSpecTool implements ToolAdapter {

    private final McpDetailReadService reads;

    @Override
    public String toolName() {
        return "ledger_spec";
    }

    @McpTool(name = "ledger_spec", description = "tool.ledger_spec", generateOutputSchema = true)
    public ReadOutputs.Spec spec(
            @McpToolParam(description = "param.spec_id") String id,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.spec(reads.spec(_hostAttestation, id));
    }
}
