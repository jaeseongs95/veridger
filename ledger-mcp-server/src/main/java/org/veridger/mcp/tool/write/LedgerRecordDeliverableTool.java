// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_record_deliverable}. */
@Component
public class LedgerRecordDeliverableTool implements ToolAdapter {

    private final RecordDeliverableService recordDeliverable;

    public LedgerRecordDeliverableTool(RecordDeliverableService recordDeliverable) {
        this.recordDeliverable = recordDeliverable;
    }

    @Override
    public String toolName() {
        return "ledger_record_deliverable";
    }

    @McpTool(name = "ledger_record_deliverable", description = "tool.ledger_record_deliverable", generateOutputSchema = true)
    public WriteOutputs.DeliverableRecorded recordDeliverable(
            @McpToolParam(description = "param.target_entity", required = true)
            @Choice(from = DeliverableTarget.class) String target_entity,
            @McpToolParam(description = "param.target_id", required = true) String target_id,
            @McpToolParam(description = "param.deliverable_kind", required = true)
            @CommonCode(group = CodeGroup.DELIVERABLE_KIND) String kind,
            @McpToolParam(description = "param.deliverable_ref", required = true) String deliverable_ref,
            @McpToolParam(description = "param.deliverable_summary", required = true) String summary,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.deliverable_location", required = false) String location,
            @McpToolParam(description = "param.check_ref", required = false) String check_ref,
            @McpToolParam(description = "param.check_result", required = false)
            @Choice(from = CheckResult.class) String check_result,
            @McpToolParam(description = "param.checked_at", required = false) String checked_at,
            @McpToolParam(description = "param.mark_done", required = false) Boolean mark_done,
            @McpToolParam(description = "param.attachment_id", required = false) String attachment_id,
            @McpToolParam(description = "param.verification_waived_reason", required = false)
            String verification_waived_reason,
            @McpToolParam(description = "param.tests_waived_reason", required = false) String tests_waived_reason,
            @McpToolParam(description = "param.rules_waived_reason", required = false) String rules_waived_reason,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.deliverableRecorded(recordDeliverable.recordDeliverable(_hostAttestation,
                new RecordDeliverableCommand(operationKey, target_entity, target_id, kind, deliverable_ref, reason,
                        location, summary, check_ref, check_result, checked_at, mark_done, attachment_id,
                        verification_waived_reason, tests_waived_reason, rules_waived_reason)));
    }
}
