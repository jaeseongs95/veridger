// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.FieldsInput;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_issue_save}. */
@Component
public class LedgerIssueSaveTool implements ToolAdapter {

    private final SaveService save;

    public LedgerIssueSaveTool(SaveService save) {
        this.save = save;
    }

    @Override
    public String toolName() {
        return "ledger_issue_save";
    }

    @McpTool(name = "ledger_issue_save", description = "tool.ledger_issue_save", generateOutputSchema = true)
    public WriteOutputs.Saved saveIssue(
            @McpToolParam(description = "field.project_id", required = false) String project_id,
            @McpToolParam(description = "field.title", required = false) String title,
            @McpToolParam(description = "field.category", required = false)
            @CommonCode(group = CodeGroup.ISSUE_CATEGORY) String category,
            @McpToolParam(description = "field.severity", required = false)
            @CommonCode(group = CodeGroup.ISSUE_SEVERITY) String severity,
            @McpToolParam(description = "field.symptom", required = false) String symptom,
            @McpToolParam(description = "field.root_cause", required = false) String root_cause,
            @McpToolParam(description = "field.owner_actor_id", required = false) String owner_actor_id,
            @McpToolParam(description = "param.save_milestone", required = false) String milestone,
            @McpToolParam(description = "param.save_milestone_id", required = false) String milestone_id,
            @McpToolParam(description = "param.issue_save_id", required = false) String id,
            @McpToolParam(description = "param.save_expected_version", required = false) Long expected_version,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.saved(save.save(_hostAttestation,
                new SaveCommand(operationKey, HistoryEntity.ISSUE.token(), id, expected_version,
                        FieldsInput.issue(project_id, title, category, severity, symptom, root_cause, owner_actor_id),
                        reason, milestone, milestone_id)));
    }
}
