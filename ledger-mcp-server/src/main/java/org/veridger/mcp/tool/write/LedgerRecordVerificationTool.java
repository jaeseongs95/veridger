// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.RecordVerificationCommand;
import org.veridger.application.write.RecordVerificationService;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.VerificationItem;
import org.veridger.mcp.tool.VerificationTarget;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_record_verification}. */
@Component
public class LedgerRecordVerificationTool implements ToolAdapter {

    private final RecordVerificationService recordVerification;

    public LedgerRecordVerificationTool(RecordVerificationService recordVerification) {
        this.recordVerification = recordVerification;
    }

    @Override
    public String toolName() {
        return "ledger_record_verification";
    }

    @McpTool(name = "ledger_record_verification", description = "tool.ledger_record_verification",
            generateOutputSchema = true)
    public WriteOutputs.VerificationRecorded recordVerification(
            @McpToolParam(description = "param.verification_project_id", required = true) String project_id,
            @McpToolParam(description = "param.verification_targets", required = true) List<VerificationTarget> targets,
            @McpToolParam(description = "param.method_summary", required = true) String method_summary,
            @McpToolParam(description = "param.verification_items", required = true) List<VerificationItem> items,
            @McpToolParam(description = "param.verification_result", required = true)
            @Choice(from = VerificationVerdict.class) String result,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.performed_at", required = false) String performed_at,
            @McpToolParam(description = "param.environment", required = false) String environment,
            @McpToolParam(description = "param.attachment_ids", required = false) List<String> attachment_ids,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.verificationRecorded(recordVerification.recordVerification(_hostAttestation,
                new RecordVerificationCommand(operationKey, project_id, VerificationTarget.inputs(targets), method_summary,
                        VerificationItem.inputs(items), result, reason, performed_at, environment, attachment_ids)));
    }
}
