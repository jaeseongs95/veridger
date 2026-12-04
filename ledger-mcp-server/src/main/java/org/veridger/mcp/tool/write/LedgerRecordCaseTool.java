// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.RecordCaseCommand;
import org.veridger.application.write.RecordCaseService;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_record_case}. */
@Component
public class LedgerRecordCaseTool implements ToolAdapter {

    private final RecordCaseService recordCase;

    public LedgerRecordCaseTool(RecordCaseService recordCase) {
        this.recordCase = recordCase;
    }

    @Override
    public String toolName() {
        return "ledger_record_case";
    }

    @McpTool(name = "ledger_record_case", description = "tool.ledger_record_case", generateOutputSchema = true)
    public WriteOutputs.CaseRecorded recordCase(
            @McpToolParam(description = "param.issue_id", required = true) String issue_id,
            @McpToolParam(description = "param.observation", required = true) String observation,
            @McpToolParam(description = "param.case_reason", required = true) String reason,
            @McpToolParam(description = "param.case_evidence", required = false) String evidence,
            @McpToolParam(description = "param.source_quote", required = false) String source_quote,
            @McpToolParam(description = "param.observed_at", required = false) String observed_at,
            @McpToolParam(description = "param.attachment_id", required = false) String attachment_id,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.caseRecorded(recordCase.recordCase(_hostAttestation,
                new RecordCaseCommand(operationKey, issue_id, observation, reason, evidence, source_quote,
                        observed_at, attachment_id)));
    }
}
