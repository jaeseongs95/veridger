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

/** MCP read tool {@code ledger_issue}. */
@Component
@RequiredArgsConstructor
public class LedgerIssueTool implements ToolAdapter {

    private final McpDetailReadService reads;

    @Override
    public String toolName() {
        return "ledger_issue";
    }

    @McpTool(name = "ledger_issue", description = "tool.ledger_issue", generateOutputSchema = true)
    public ReadOutputs.Issue issue(
            @McpToolParam(description = "param.issue_id") String id,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.issue(reads.issue(_hostAttestation, id));
    }
}
