// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_transition}. */
@Component
@RequiredArgsConstructor
public class LedgerTransitionTool implements ToolAdapter {

    private final TransitionService transition;

    @Override
    public String toolName() {
        return "ledger_transition";
    }

    @McpTool(name = "ledger_transition", description = "tool.ledger_transition", generateOutputSchema = true)
    public WriteOutputs.Transitioned transition(
            @McpToolParam(description = "param.entity")
            @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK"}) String entity,
            @McpToolParam(description = "param.id") String id,
            @McpToolParam(description = "param.expected_version") Long expected_version,
            @McpToolParam(description = "param.transition_to")
            @Choice(from = {IssueStatus.class, SpecStatus.class, TaskState.class},
                    verification = Choice.Verification.EXCLUDED) String to,
            @McpToolParam(description = "param.reason") String reason,
            @McpToolParam(description = "param.evidence_uri", required = false) @Nullable String evidence_uri,
            @McpToolParam(description = "param.evidence_sha256", required = false) @Nullable String evidence_sha256,
            @McpToolParam(description = "param.merged_into", required = false) @Nullable String merged_into,
            @McpToolParam(description = "param.attachment_id", required = false) @Nullable String attachment_id,
            @McpToolParam(description = "param.tests_waived_reason", required = false)
            @Nullable String tests_waived_reason,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WriteOutputs.transitioned(transition.transition(_hostAttestation,
                new TransitionCommand(operationKey, entity, id, expected_version, to, reason, evidence_uri,
                        evidence_sha256, merged_into, attachment_id, null, tests_waived_reason, null, null, null)));
    }
}
