// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.ListService;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.domain.rule.TaskState;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_tasks}. */
@Component
public class LedgerTasksTool implements ToolAdapter {

    private final McpCatalogReadService reads;

    public LedgerTasksTool(McpCatalogReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_tasks";
    }

    @McpTool(name = "ledger_tasks", description = "tool.ledger_tasks", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.TaskRow> tasks(
            @McpToolParam(description = "param.project", required = true) String project,
            @McpToolParam(description = "param.task_state", required = false)
            @Choice(from = TaskState.class) String state,
            @McpToolParam(description = "param.owner", required = false) String owner,
            @McpToolParam(description = "param.attention_kind", required = false) String attention,
            @McpToolParam(description = "param.milestone", required = false) String milestone,
            @McpToolParam(description = "param.milestone_filter_id", required = false) String milestone_id,
            @McpToolParam(description = "param.max_rows", required = false) Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return ReadOutputs.page(reads.tasks(_hostAttestation, new ListService.TasksQuery(project, state, owner,
                attention, max_rows, cursor, milestone, milestone_id)), ReadOutputs::taskRow);
    }
}
