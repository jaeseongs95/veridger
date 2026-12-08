// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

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
public class LedgerSpecSaveTool implements ToolAdapter {

    private final SaveService save;

    public LedgerSpecSaveTool(SaveService save) {
        this.save = save;
    }

    @Override
    public String toolName() {
        return "ledger_spec_save";
    }

    @McpTool(name = "ledger_spec_save", description = "tool.ledger_spec_save", generateOutputSchema = true)
    public WriteOutputs.Saved saveSpec(
            @McpToolParam(description = "field.project_id", required = false) String project_id,
            @McpToolParam(description = "field.parent_id", required = false) String parent_id,
            @McpToolParam(description = "field.title", required = false) String title,
            @McpToolParam(description = "field.summary", required = false) String summary,
            @McpToolParam(description = "field.acceptance_criteria", required = false) String acceptance_criteria,
            @McpToolParam(description = "field.priority", required = false) String priority,
            @McpToolParam(description = "field.owner_actor_id", required = false) String owner_actor_id,
            @McpToolParam(description = "field.origin_ref", required = false) String origin_ref,
            @McpToolParam(description = "field.origin_quote", required = false) String origin_quote,
            @McpToolParam(description = "param.save_milestone", required = false) String milestone,
            @McpToolParam(description = "param.save_milestone_id", required = false) String milestone_id,
            @McpToolParam(description = "param.spec_save_id", required = false) String id,
            @McpToolParam(description = "param.save_expected_version", required = false) Long expected_version,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.saved(save.save(_hostAttestation,
                new SaveCommand(operationKey, HistoryEntity.SPEC.token(), id, expected_version,
                        FieldsInput.spec(project_id, parent_id, title, summary, acceptance_criteria, priority,
                                owner_actor_id, origin_ref, origin_quote),
                        reason, milestone, milestone_id)));
    }
}
