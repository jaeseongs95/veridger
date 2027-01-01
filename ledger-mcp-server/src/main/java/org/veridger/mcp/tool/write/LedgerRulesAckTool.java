// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.RulesAckCommand;
import org.veridger.application.write.WorkRuleWriteService;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WorkRuleOutputs;

/** MCP write tool {@code ledger_rules_ack}. */
@Component
@RequiredArgsConstructor
public class LedgerRulesAckTool implements ToolAdapter {

    private final WorkRuleWriteService writes;

    @Override
    public String toolName() {
        return "ledger_rules_ack";
    }

    @McpTool(name = "ledger_rules_ack", description = "tool.ledger_rules_ack", generateOutputSchema = true)
    public WorkRuleOutputs.RulesAcked ack(
            @McpToolParam(description = "param.rule_project_id") String project_id,
            @McpToolParam(description = "param.rules_rev") Long rules_rev,
            @McpToolParam(description = "param.rules_sha256", required = false) @Nullable String rules_sha256,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WorkRuleOutputs.acked(writes.ack(_hostAttestation,
                new RulesAckCommand(operationKey, project_id, rules_rev, rules_sha256)));
    }
}
