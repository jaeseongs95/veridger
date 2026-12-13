// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.ListService;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_specs}. */
@Component
public class LedgerSpecsTool implements ToolAdapter {

    private final McpCatalogReadService reads;

    public LedgerSpecsTool(McpCatalogReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_specs";
    }

    @McpTool(name = "ledger_specs", description = "tool.ledger_specs", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.SpecRow> specs(
            @McpToolParam(description = "param.project", required = true) String project,
            @McpToolParam(description = "param.spec_status", required = false)
            @Choice(from = SpecStatus.class) String status,
            @McpToolParam(description = "param.parent_spec_id", required = false) String parent_id,
            @McpToolParam(description = "param.priority_filter", required = false) String priority,
            @McpToolParam(description = "param.owner", required = false) String owner,
            @McpToolParam(description = "param.attention_kind", required = false) String attention,
            @McpToolParam(description = "param.milestone", required = false) String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) String milestone_id,
            @McpToolParam(description = "param.max_rows", required = false) Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return ReadOutputs.page(reads.specs(_hostAttestation, new ListService.SpecsQuery(project, status, parent_id,
                priority, owner, attention, max_rows, cursor, milestone, milestone_id)),
                ReadOutputs::specRow);
    }
}
