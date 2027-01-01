// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.AdrSaveCommand;
import org.veridger.application.write.AdrService;
import org.veridger.domain.rule.AdrStatus;
import org.veridger.mcp.tool.AdrLink;
import org.veridger.mcp.tool.AdrOutputs;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP write tool {@code ledger_adr_save}. */
@Component
@RequiredArgsConstructor
public class LedgerAdrSaveTool implements ToolAdapter {

    private final AdrService adrs;

    @Override
    public String toolName() {
        return "ledger_adr_save";
    }

    @McpTool(name = "ledger_adr_save", description = "tool.ledger_adr_save", generateOutputSchema = true)
    public AdrOutputs.AdrSaved saveAdr(
            @McpToolParam(description = "param.adr_project_id", required = false) @Nullable String project_id,
            @McpToolParam(description = "param.adr_id", required = false) @Nullable String id,
            @McpToolParam(description = "param.adr_expected_version", required = false) @Nullable Long expected_version,
            @McpToolParam(description = "param.adr_title", required = false) @Nullable String title,
            @McpToolParam(description = "param.adr_context", required = false) @Nullable String context,
            @McpToolParam(description = "param.adr_decision", required = false) @Nullable String decision,
            @McpToolParam(description = "param.adr_alternatives", required = false) @Nullable String alternatives,
            @McpToolParam(description = "param.adr_consequences", required = false) @Nullable String consequences,
            @McpToolParam(description = "field.owner_actor_id", required = false) @Nullable String owner_actor_id,
            @McpToolParam(description = "field.origin_ref", required = false) @Nullable String origin_ref,
            @McpToolParam(description = "param.adr_status", required = false)
            @Choice(from = AdrStatus.class) @Nullable String status,
            @McpToolParam(description = "param.adr_supersedes", required = false) @Nullable List<String> supersedes,
            @McpToolParam(description = "param.adr_superseded_by", required = false) @Nullable String superseded_by,
            @McpToolParam(description = "param.adr_links", required = false) @Nullable List<AdrLink> links,
            @McpToolParam(description = "param.reason") String reason,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return AdrOutputs.saved(adrs.save(_hostAttestation, new AdrSaveCommand(operationKey, id, expected_version,
                project_id, title, context, decision, alternatives, consequences, owner_actor_id, origin_ref, status,
                supersedes, superseded_by, AdrLink.inputs(links),
                reason)));
    }
}
