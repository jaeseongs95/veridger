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

/** MCP write tool {@code ledger_task_save}. */
@Component
@RequiredArgsConstructor
public class LedgerTaskSaveTool implements ToolAdapter {

    private final SaveService save;

    @Override
    public String toolName() {
        return "ledger_task_save";
    }

    @McpTool(name = "ledger_task_save", description = "tool.ledger_task_save", generateOutputSchema = true)
    public WriteOutputs.Saved saveTask(
            @McpToolParam(description = "field.project_id", required = false) @Nullable String project_id,
            @McpToolParam(description = "field.title", required = false) @Nullable String title,
            @McpToolParam(description = "field.purpose", required = false) @Nullable String purpose,
            @McpToolParam(description = "field.success_condition", required = false) @Nullable String success_condition,
            @McpToolParam(description = "field.owner_actor_id", required = false) @Nullable String owner_actor_id,
            @McpToolParam(description = "field.origin_ref", required = false) @Nullable String origin_ref,
            @McpToolParam(description = "field.origin_quote", required = false) @Nullable String origin_quote,
            @McpToolParam(description = "param.save_milestone", required = false) @Nullable String milestone,
            @McpToolParam(description = "param.save_milestone_id", required = false) @Nullable String milestone_id,
            @McpToolParam(description = "param.task_save_id", required = false) @Nullable String id,
            @McpToolParam(description = "param.save_expected_version", required = false)
            @Nullable Long expected_version,
            @McpToolParam(description = "param.reason") String reason,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WriteOutputs.saved(save.save(_hostAttestation,
                new SaveCommand(operationKey, HistoryEntity.TASK.token(), id, expected_version,
                        FieldsInput.task(project_id, title, purpose, success_condition, owner_actor_id, origin_ref,
                                origin_quote),
                        reason, milestone, milestone_id)));
    }
}
