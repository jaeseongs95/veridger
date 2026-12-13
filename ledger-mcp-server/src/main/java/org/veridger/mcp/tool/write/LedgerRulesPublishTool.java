// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.RulesPublishCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WorkRuleOutputs;

/** MCP delegated reviewer write tool {@code ledger_rules_publish}. */
@Component
public class LedgerRulesPublishTool implements ToolAdapter {

    private final WorkRuleWriteService writes;

    public LedgerRulesPublishTool(WorkRuleWriteService writes) {
        this.writes = writes;
    }

    @Override
    public String toolName() {
        return "ledger_rules_publish";
    }

    @McpTool(name = "ledger_rules_publish", description = "tool.ledger_rules_publish", generateOutputSchema = true)
    public WorkRuleOutputs.RulesPublished publish(
            @McpToolParam(description = "param.rule_project_id", required = true) String project_id,
            @McpToolParam(description = "param.expected_draft_rev", required = true) Long expected_draft_rev,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WorkRuleOutputs.published(writes.publish(_hostAttestation,
                new RulesPublishCommand(operationKey, project_id, expected_draft_rev, reason)));
    }
}
