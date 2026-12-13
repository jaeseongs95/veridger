// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.RuleProposeCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.workrule.WorkRuleDraftAction;
import org.veridger.domain.workrule.WorkRuleLevel;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WorkRuleOutputs;

/** MCP write tool {@code ledger_rule_propose}. */
@Component
public class LedgerRuleProposeTool implements ToolAdapter {

    private final WorkRuleWriteService writes;

    public LedgerRuleProposeTool(WorkRuleWriteService writes) {
        this.writes = writes;
    }

    @Override
    public String toolName() {
        return "ledger_rule_propose";
    }

    @McpTool(name = "ledger_rule_propose", description = "tool.ledger_rule_propose", generateOutputSchema = true)
    public WorkRuleOutputs.RuleProposed propose(
            @McpToolParam(description = "param.rule_project_id", required = true) String project_id,
            @McpToolParam(description = "param.rule_set_code", required = true) String set_code,
            @McpToolParam(description = "param.rule_action", required = true)
            @Choice(from = WorkRuleDraftAction.class) String action,
            @McpToolParam(description = "param.rule_target_rule_id", required = false) String target_rule_id,
            @McpToolParam(description = "param.rule_title", required = false) String title,
            @McpToolParam(description = "param.rule_body", required = false) String body,
            @McpToolParam(description = "param.rule_level", required = false)
            @Choice(from = WorkRuleLevel.class) String level,
            @McpToolParam(description = "param.rule_phases", required = false)
            @Choice(from = WorkRulePhase.class) List<String> phases,
            @McpToolParam(description = "param.rule_role", required = false)
            @Choice(from = WorkRuleRole.class) String role,
            @McpToolParam(description = "param.rule_kind", required = false)
            @CommonCode(group = CodeGroup.WORK_RULE_KIND) String kind,
            @McpToolParam(description = "param.rule_adr_ref", required = false) String adr_ref,
            @McpToolParam(description = "param.rule_source_quote", required = false) String source_quote,
            @McpToolParam(description = "param.rule_overrides_rule_id", required = false) String overrides_rule_id,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WorkRuleOutputs.proposed(writes.propose(_hostAttestation, new RuleProposeCommand(operationKey,
                project_id, set_code, action, target_rule_id, title, body, level, phases, role, kind, adr_ref,
                source_quote, overrides_rule_id, reason)));
    }
}
