// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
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
@RequiredArgsConstructor
public class LedgerAttentionTool implements ToolAdapter {

    private final McpQueryReadService reads;

    @Override
    public String toolName() {
        return "ledger_attention";
    }

    @McpTool(name = "ledger_attention", description = "tool.ledger_attention", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.AttentionRow> attention(
            @McpToolParam(description = "param.project", required = false) @Nullable String project,
            @McpToolParam(description = "param.attention_filter", required = false)
            @Choice(from = AttentionKind.class) @Nullable String kind,
            @McpToolParam(description = "param.milestone", required = false) @Nullable String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) @Nullable String milestone_id,
            @McpToolParam(description = "param.include_attention_context", required = false)
            @Nullable Boolean include_context,
            @McpToolParam(description = "param.max_rows", required = false) @Nullable Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) @Nullable String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.page(reads.attention(_hostAttestation,
                new AttentionService.AttentionQuery(project, kind, milestone, max_rows, cursor, milestone_id),
                include_context), ReadOutputs::attentionRow);
    }
}
