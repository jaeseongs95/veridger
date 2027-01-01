// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_projects}. */
@Component
@RequiredArgsConstructor
public class LedgerProjectsTool implements ToolAdapter {

    private final McpCatalogReadService reads;

    @Override
    public String toolName() {
        return "ledger_projects";
    }

    @McpTool(name = "ledger_projects", description = "tool.ledger_projects", generateOutputSchema = true)
    public ReadOutputs.ProjectItems projects(
            @McpToolParam(description = "param.project", required = false) @Nullable String project,
            @McpToolParam(description = "param.project_display_name", required = false) @Nullable String display_name,
            @McpToolParam(description = "param.include_milestones", required = false)
            @Nullable Boolean include_milestones,
            @McpToolParam(description = "param.include_inactive_milestones", required = false)
            @Nullable Boolean include_inactive,
            @McpToolParam(description = "param.include_attribute_defs", required = false)
            @Nullable Boolean include_attribute_defs,
            @McpToolParam(description = "param.max_rows", required = false) @Nullable Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) @Nullable String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.projects(reads.projectCatalog(_hostAttestation,
                new CatalogService.ProjectsQuery(max_rows, cursor, project, display_name), include_milestones,
                include_inactive, include_attribute_defs));
    }
}
