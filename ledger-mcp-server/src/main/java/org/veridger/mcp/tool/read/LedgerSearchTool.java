// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpQueryReadService;
import org.veridger.application.read.SearchService;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.SearchMatch;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_search}. */
@Component
@RequiredArgsConstructor
public class LedgerSearchTool implements ToolAdapter {

    private final McpQueryReadService reads;

    @Override
    public String toolName() {
        return "ledger_search";
    }

    @McpTool(name = "ledger_search", description = "tool.ledger_search", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.Hit> search(
            @McpToolParam(description = "param.project", required = false) @Nullable String project,
            @McpToolParam(description = "param.search_kinds", required = false)
            @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK", "ADR"}) @Nullable List<String> kinds,
            @McpToolParam(description = "param.keywords", required = false) @Nullable List<String> keywords,
            @McpToolParam(description = "param.match", required = false)
            @Choice(from = SearchMatch.class) @Nullable String match,
            @McpToolParam(description = "param.exclude_status", required = false) @Nullable List<String> exclude_status,
            @McpToolParam(description = "param.created_from", required = false) @Nullable String created_from,
            @McpToolParam(description = "param.created_to", required = false) @Nullable String created_to,
            @McpToolParam(description = "param.milestone", required = false) @Nullable String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) @Nullable String milestone_id,
            @McpToolParam(description = "param.max_rows", required = false) @Nullable Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) @Nullable String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.page(reads.search(_hostAttestation, new SearchService.SearchQuery(project, kinds, keywords,
                match, exclude_status, created_from, created_to, max_rows, cursor, milestone, milestone_id)),
                ReadOutputs::hit);
    }
}
