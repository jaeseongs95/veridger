// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import java.util.List;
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
public class LedgerSearchTool implements ToolAdapter {

    private final McpQueryReadService reads;

    public LedgerSearchTool(McpQueryReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_search";
    }

    @McpTool(name = "ledger_search", description = "tool.ledger_search", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.Hit> search(
            @McpToolParam(description = "param.project", required = false) String project,
            @McpToolParam(description = "param.search_kinds", required = false)
            @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK", "CRITERION", "ADR"}) List<String> kinds,
            @McpToolParam(description = "param.keywords", required = false) List<String> keywords,
            @McpToolParam(description = "param.match", required = false)
            @Choice(from = SearchMatch.class) String match,
            @McpToolParam(description = "param.exclude_status", required = false) List<String> exclude_status,
            @McpToolParam(description = "param.created_from", required = false) String created_from,
            @McpToolParam(description = "param.created_to", required = false) String created_to,
            @McpToolParam(description = "param.milestone", required = false) String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) String milestone_id,
            @McpToolParam(description = "param.max_rows", required = false) Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return ReadOutputs.page(reads.search(_hostAttestation, new SearchService.SearchQuery(project, kinds, keywords,
                match, exclude_status, created_from, created_to, max_rows, cursor, milestone, milestone_id)),
                ReadOutputs::hit);
    }
}
