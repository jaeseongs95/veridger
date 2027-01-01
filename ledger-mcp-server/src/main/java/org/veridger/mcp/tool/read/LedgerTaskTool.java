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

/** MCP read tool {@code ledger_task}. */
@Component
@RequiredArgsConstructor
public class LedgerTaskTool implements ToolAdapter {

    private final McpDetailReadService reads;

    @Override
    public String toolName() {
        return "ledger_task";
    }

    @McpTool(name = "ledger_task", description = "tool.ledger_task", generateOutputSchema = true)
    public ReadOutputs.Task task(
            @McpToolParam(description = "param.task_id") String id,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.task(reads.task(_hostAttestation, id));
    }
}
