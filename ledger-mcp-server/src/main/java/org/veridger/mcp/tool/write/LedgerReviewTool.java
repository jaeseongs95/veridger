// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_review}. */
@Component
@RequiredArgsConstructor
public class LedgerReviewTool implements ToolAdapter {

    private final ReviewService review;

    @Override
    public String toolName() {
        return "ledger_review";
    }

    @McpTool(name = "ledger_review", description = "tool.ledger_review", generateOutputSchema = true)
    public WriteOutputs.Transitioned review(
            @McpToolParam(description = "param.review_entity")
            @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK"}) String entity,
            @McpToolParam(description = "param.id") String id,
            @McpToolParam(description = "param.expected_version") Long expected_version,
            @McpToolParam(description = "param.review_to")
            @Choice(from = {IssueStatus.class, SpecStatus.class, TaskState.class}) String to,
            @McpToolParam(description = "param.reason") String reason,
            @McpToolParam(description = "param.review_evidence_uri", required = false) @Nullable String evidence_uri,
            @McpToolParam(description = "param.evidence_sha256", required = false) @Nullable String evidence_sha256,
            @McpToolParam(description = "param.attachment_id", required = false) @Nullable String attachment_id,
            @McpToolParam(description = "param.cases_to_return", required = false)
            @Nullable List<String> cases_to_return,
            @McpToolParam(description = "param.items_to_return", required = false)
            @Nullable List<String> items_to_return,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WriteOutputs.transitioned(review.review(_hostAttestation,
                new TransitionCommand(operationKey, entity, id, expected_version, to, reason, evidence_uri,
                        evidence_sha256, null, attachment_id, null, null, null, cases_to_return, items_to_return)));
    }
}
