// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.AdrReadService;
import org.veridger.application.read.McpDetailReadService;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.mcp.tool.AdrOutputs;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_adrs}. */
@Component
@RequiredArgsConstructor
public class LedgerAdrsTool implements ToolAdapter {

    private final McpDetailReadService reads;

    @Override
    public String toolName() {
        return "ledger_adrs";
    }

    @McpTool(name = "ledger_adrs", description = "tool.ledger_adrs", generateOutputSchema = true)
    public ReadOutputs.Items<AdrOutputs.AdrRow> adrs(
            @McpToolParam(description = "param.adr_project") String project,
            @McpToolParam(description = "param.adr_status_filter", required = false)
            @Choice(from = AdrStatus.class, fixed = {AdrReadService.VALID, AdrReadService.ALL}) @Nullable String status,
            @McpToolParam(description = "param.adr_query", required = false) @Nullable String query,
            @McpToolParam(description = "param.max_rows", required = false) @Nullable Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) @Nullable String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.page(reads.adrs(_hostAttestation,
                new AdrReadService.ListQuery(project, status, query, max_rows, cursor)), AdrOutputs::row);
    }
}
