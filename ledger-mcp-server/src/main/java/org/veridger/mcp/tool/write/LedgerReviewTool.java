// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.domain.rule.CriterionState;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.IssueStatus;
import org.veridger.domain.rule.SpecStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_review}. */
@Component
public class LedgerReviewTool implements ToolAdapter {

    private final ReviewService review;

    public LedgerReviewTool(ReviewService review) {
        this.review = review;
    }

    @Override
    public String toolName() {
        return "ledger_review";
    }

    @McpTool(name = "ledger_review", description = "tool.ledger_review", generateOutputSchema = true)
    public WriteOutputs.Transitioned review(
            @McpToolParam(description = "param.review_entity", required = true)
            @Choice(from = HistoryEntity.class, only = {"ISSUE", "SPEC", "TASK", "CRITERION", "TEST_PLAN"},
                    fixed = {"test_waiver"}) String entity,
            @McpToolParam(description = "param.id", required = true) String id,
            @McpToolParam(description = "param.expected_version", required = true) Long expected_version,
            @McpToolParam(description = "param.review_to", required = true)
            @Choice(from = {IssueStatus.class, SpecStatus.class, TaskState.class, CriterionState.class},
                    fixed = {"PUBLISHED", "ABANDONED", "APPROVED", "REJECTED"}) String to,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.review_evidence_uri", required = false) String evidence_uri,
            @McpToolParam(description = "param.evidence_sha256", required = false) String evidence_sha256,
            @McpToolParam(description = "param.attachment_id", required = false) String attachment_id,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.transitioned(review.review(_hostAttestation,
                new TransitionCommand(operationKey, entity, id, expected_version, to, reason, evidence_uri,
                        evidence_sha256, null, attachment_id)));
    }
}
