// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpDetailReadService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_task}. */
@Component
public class LedgerTaskTool implements ToolAdapter {

    private final McpDetailReadService reads;

    public LedgerTaskTool(McpDetailReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_task";
    }

    @McpTool(name = "ledger_task", description = "tool.ledger_task", generateOutputSchema = true)
    public ReadOutputs.Task task(
            @McpToolParam(description = "param.task_id", required = true) String id,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return ReadOutputs.task(reads.task(_hostAttestation, id));
    }
}
