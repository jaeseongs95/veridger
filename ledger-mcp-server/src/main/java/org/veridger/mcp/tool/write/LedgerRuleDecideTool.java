// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.RuleDecideCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.domain.workrule.RuleProposalDecision;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WorkRuleOutputs;

/** MCP delegated reviewer write tool {@code ledger_rule_decide}. */
@Component
public class LedgerRuleDecideTool implements ToolAdapter {

    private final WorkRuleWriteService writes;

    public LedgerRuleDecideTool(WorkRuleWriteService writes) {
        this.writes = writes;
    }

    @Override
    public String toolName() {
        return "ledger_rule_decide";
    }

    @McpTool(name = "ledger_rule_decide", description = "tool.ledger_rule_decide", generateOutputSchema = true)
    public WorkRuleOutputs.RuleDecided decide(
            @McpToolParam(description = "param.rule_project_id", required = true) String project_id,
            @McpToolParam(description = "param.rule_proposal_id", required = true) String proposal_id,
            @McpToolParam(description = "param.rule_decision", required = true)
            @Choice(from = RuleProposalDecision.class) String decision,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.expected_version", required = true) Long expected_version,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WorkRuleOutputs.decided(writes.decide(_hostAttestation,
                new RuleDecideCommand(operationKey, project_id, proposal_id, decision, reason, expected_version)));
    }
}
