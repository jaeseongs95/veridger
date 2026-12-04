// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_correct}. */
@Component
public class LedgerCorrectTool implements ToolAdapter {

    private final CorrectService correct;

    public LedgerCorrectTool(CorrectService correct) {
        this.correct = correct;
    }

    @Override
    public String toolName() {
        return "ledger_correct";
    }

    @McpTool(name = "ledger_correct", description = "tool.ledger_correct", generateOutputSchema = true)
    public WriteOutputs.Corrected correct(
            @McpToolParam(description = "param.history_id", required = true) Long history_id,
            @McpToolParam(description = "param.correct_reason", required = true) String reason,
            @McpToolParam(description = "param.attachment_id", required = false) String attachment_id,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.corrected(correct.correct(_hostAttestation,
                new CorrectCommand(operationKey, history_id, reason, attachment_id)));
    }
}
