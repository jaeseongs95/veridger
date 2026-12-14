// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.McpQueryReadService;
import org.veridger.domain.rule.AttentionKind;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_attention}. */
@Component
public class LedgerAttentionTool implements ToolAdapter {

    private final McpQueryReadService reads;

    public LedgerAttentionTool(McpQueryReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_attention";
    }

    @McpTool(name = "ledger_attention", description = "tool.ledger_attention", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.AttentionRow> attention(
            @McpToolParam(description = "param.project", required = false) String project,
            @McpToolParam(description = "param.attention_filter", required = false)
            @Choice(from = AttentionKind.class) String kind,
            @McpToolParam(description = "param.milestone", required = false) String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) String milestone_id,
            @McpToolParam(description = "param.include_attention_context", required = false) Boolean include_context,
            @McpToolParam(description = "param.max_rows", required = false) Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return ReadOutputs.page(reads.attention(_hostAttestation,
                new AttentionService.AttentionQuery(project, kind, milestone, max_rows, cursor, milestone_id),
                include_context), ReadOutputs::attentionRow);
    }
}
