// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpDetailReadService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_get}. */
@Component
public class LedgerGetTool implements ToolAdapter {

    private final McpDetailReadService reads;

    public LedgerGetTool(McpDetailReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_get";
    }

    @McpTool(name = "ledger_get", description = "tool.ledger_get", generateOutputSchema = true)
    public ReadOutputs.Got get(@McpToolParam(description = "param.ids", required = true) List<String> ids,
            @McpToolParam(description = "param.include_details", required = false) Boolean include_details,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return ReadOutputs.got(reads.get(_hostAttestation, ids, include_details));
    }
}
