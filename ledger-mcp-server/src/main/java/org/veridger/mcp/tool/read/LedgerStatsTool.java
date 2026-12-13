// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpQueryReadService;
import org.veridger.application.read.StatsService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_stats}. */
@Component
public class LedgerStatsTool implements ToolAdapter {

    private final McpQueryReadService reads;

    public LedgerStatsTool(McpQueryReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_stats";
    }

    @McpTool(name = "ledger_stats", description = "tool.ledger_stats", generateOutputSchema = true)
    public ReadOutputs.Stats stats(@McpToolParam(description = "param.project", required = false) String project,
            @McpToolParam(description = "param.bucket", required = false) String bucket,
            @McpToolParam(description = "param.milestone", required = false) String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) String milestone_id,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return ReadOutputs.stats(reads.stats(_hostAttestation,
                new StatsService.StatsQuery(project, bucket, milestone, milestone_id)));
    }
}
