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

/** MCP write tool {@code ledger_criterion_save}. */
@Component
public class LedgerCriterionSaveTool implements ToolAdapter {

    private final SaveService save;

    public LedgerCriterionSaveTool(SaveService save) {
        this.save = save;
    }

    @Override
    public String toolName() {
        return "ledger_criterion_save";
    }

    @McpTool(name = "ledger_criterion_save", description = "tool.ledger_criterion_save", generateOutputSchema = true)
    public WriteOutputs.Saved saveCriterion(
            @McpToolParam(description = "field.project_id", required = false) String project_id,
            @McpToolParam(description = "param.criterion_save_id", required = true) String id,
            @McpToolParam(description = "field.milestone", required = false) String milestone,
            @McpToolParam(description = "field.milestone_id", required = false) String milestone_id,
            @McpToolParam(description = "field.goal_label", required = false) String goal_label,
            @McpToolParam(description = "field.code", required = false) String code,
            @McpToolParam(description = "field.criterion_text", required = false) String criterion_text,
            @McpToolParam(description = "param.save_expected_version", required = false) Long expected_version,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.saved(save.save(_hostAttestation,
                new SaveCommand(operationKey, HistoryEntity.CRITERION.token(), id, expected_version,
                        FieldsInput.criterion(project_id, milestone, milestone_id, goal_label, code, criterion_text),
                        reason)));
    }
}
