// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.ListService;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_issues}. */
@Component
public class LedgerIssuesTool implements ToolAdapter {

    private final McpCatalogReadService reads;

    public LedgerIssuesTool(McpCatalogReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_issues";
    }

    @McpTool(name = "ledger_issues", description = "tool.ledger_issues", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.IssueRow> issues(
            @McpToolParam(description = "param.project", required = true) String project,
            @McpToolParam(description = "param.issue_status", required = false)
            @Choice(from = IssueStatus.class) String status,
            @McpToolParam(description = "param.severity", required = false) String severity,
            @McpToolParam(description = "param.category", required = false) String category,
            @McpToolParam(description = "param.attention_kind", required = false) String attention,
            @McpToolParam(description = "param.owner", required = false) String owner,
            @McpToolParam(description = "param.milestone", required = false) String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) String milestone_id,
            @McpToolParam(description = "param.max_rows", required = false) Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return ReadOutputs.page(reads.issues(_hostAttestation, new ListService.IssuesQuery(project, status, severity,
                category, null, null, owner, attention, null, null, max_rows, cursor, milestone, milestone_id)),
                ReadOutputs::issueRow);
    }
}
