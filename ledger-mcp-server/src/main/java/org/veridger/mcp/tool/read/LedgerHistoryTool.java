// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.HistoryService;
import org.veridger.application.read.McpQueryReadService;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_history}. */
@Component
@RequiredArgsConstructor
public class LedgerHistoryTool implements ToolAdapter {

    private final McpQueryReadService reads;

    @Override
    public String toolName() {
        return "ledger_history";
    }

    @McpTool(name = "ledger_history", description = "tool.ledger_history", generateOutputSchema = true)
    public ReadOutputs.HistoryItems history(
            @McpToolParam(description = "param.history_ids", required = false) @Nullable List<Long> ids,
            @McpToolParam(description = "param.id_from", required = false) @Nullable Long id_from,
            @McpToolParam(description = "param.id_to", required = false) @Nullable Long id_to,
            @McpToolParam(description = "param.history_entity", required = false)
            @Choice(from = HistoryEntity.class) @Nullable String entity,
            @McpToolParam(description = "param.entity_id", required = false) @Nullable String entity_id,
            @McpToolParam(description = "param.project", required = false) @Nullable String project,
            @McpToolParam(description = "param.op", required = false)
            @Choice(from = HistoryOp.class) @Nullable String op,
            @McpToolParam(description = "param.history_author_id", required = false) @Nullable String author_id,
            @McpToolParam(description = "param.at_from", required = false) @Nullable String at_from,
            @McpToolParam(description = "param.at_to", required = false) @Nullable String at_to,
            @McpToolParam(description = "param.include_before", required = false) @Nullable Boolean include_before,
            @McpToolParam(description = "param.milestone", required = false) @Nullable String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) @Nullable String milestone_id,
            @McpToolParam(description = "param.max_rows", required = false) @Nullable Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) @Nullable String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.history(reads.history(_hostAttestation, new HistoryService.HistoryQuery(ids, id_from, id_to,
                entity, entity_id, project, op, author_id, at_from, at_to, include_before, max_rows, cursor, milestone,
                milestone_id)), include_before);
    }
}
