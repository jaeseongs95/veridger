// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_transition}. */
@Component
public class LedgerTransitionTool implements ToolAdapter {

    private final TransitionService transition;

    public LedgerTransitionTool(TransitionService transition) {
        this.transition = transition;
    }

    @Override
    public String toolName() {
        return "ledger_transition";
    }

    @McpTool(name = "ledger_transition", description = "tool.ledger_transition", generateOutputSchema = true)
    public WriteOutputs.Transitioned transition(
            @McpToolParam(description = "param.entity", required = true)
            @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK", "CRITERION"}) String entity,
            @McpToolParam(description = "param.id", required = true) String id,
            @McpToolParam(description = "param.expected_version", required = true) Long expected_version,
            @McpToolParam(description = "param.transition_to", required = true)
            @Choice(from = {IssueStatus.class, SpecStatus.class, TaskState.class, CriterionState.class},
                    verification = Choice.Verification.EXCLUDED) String to,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.evidence_uri", required = false) String evidence_uri,
            @McpToolParam(description = "param.evidence_sha256", required = false) String evidence_sha256,
            @McpToolParam(description = "param.merged_into", required = false) String merged_into,
            @McpToolParam(description = "param.attachment_id", required = false) String attachment_id,
            @McpToolParam(description = "param.verification_waived_reason", required = false)
            String verification_waived_reason,
            @McpToolParam(description = "param.tests_waived_reason", required = false) String tests_waived_reason,
            @McpToolParam(description = "param.rules_waived_reason", required = false) String rules_waived_reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.transitioned(transition.transition(_hostAttestation,
                new TransitionCommand(operationKey, entity, id, expected_version, to, reason, evidence_uri,
                        evidence_sha256, merged_into, attachment_id, verification_waived_reason, tests_waived_reason,
                        rules_waived_reason)));
    }
}
