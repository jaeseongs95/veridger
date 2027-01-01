// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_spec_save}. */
@Component
@RequiredArgsConstructor
public class LedgerSpecSaveTool implements ToolAdapter {

    private final SaveService save;

    @Override
    public String toolName() {
        return "ledger_spec_save";
    }

    @McpTool(name = "ledger_spec_save", description = "tool.ledger_spec_save", generateOutputSchema = true)
    public WriteOutputs.Saved saveSpec(
            @McpToolParam(description = "field.project_id", required = false) @Nullable String project_id,
            @McpToolParam(description = "field.parent_id", required = false) @Nullable String parent_id,
            @McpToolParam(description = "field.title", required = false) @Nullable String title,
            @McpToolParam(description = "field.summary", required = false) @Nullable String summary,
            @McpToolParam(description = "field.acceptance_criteria", required = false)
            @Nullable String acceptance_criteria,
            @McpToolParam(description = "field.priority", required = false) @Nullable String priority,
            @McpToolParam(description = "field.owner_actor_id", required = false) @Nullable String owner_actor_id,
            @McpToolParam(description = "field.origin_ref", required = false) @Nullable String origin_ref,
            @McpToolParam(description = "field.origin_quote", required = false) @Nullable String origin_quote,
            @McpToolParam(description = "param.save_milestone", required = false) @Nullable String milestone,
            @McpToolParam(description = "param.save_milestone_id", required = false) @Nullable String milestone_id,
            @McpToolParam(description = "param.spec_save_id", required = false) @Nullable String id,
            @McpToolParam(description = "param.save_expected_version", required = false)
            @Nullable Long expected_version,
            @McpToolParam(description = "param.reason") String reason,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WriteOutputs.saved(save.save(_hostAttestation,
                new SaveCommand(operationKey, HistoryEntity.SPEC.token(), id, expected_version,
                        FieldsInput.spec(project_id, parent_id, title, summary, acceptance_criteria, priority,
                                owner_actor_id, origin_ref, origin_quote),
                        reason, milestone, milestone_id)));
    }
}
