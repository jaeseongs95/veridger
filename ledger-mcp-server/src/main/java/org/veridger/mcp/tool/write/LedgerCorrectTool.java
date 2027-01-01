// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.CorrectCommand;
import org.veridger.application.write.CorrectService;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_correct}. */
@Component
@RequiredArgsConstructor
public class LedgerCorrectTool implements ToolAdapter {

    private final CorrectService correct;

    @Override
    public String toolName() {
        return "ledger_correct";
    }

    @McpTool(name = "ledger_correct", description = "tool.ledger_correct", generateOutputSchema = true)
    public WriteOutputs.Corrected correct(
            @McpToolParam(description = "param.history_id") Long history_id,
            @McpToolParam(description = "param.correct_reason") String reason,
            @McpToolParam(description = "param.attachment_id", required = false) @Nullable String attachment_id,
            @McpToolParam(description = "param.operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WriteOutputs.corrected(correct.correct(_hostAttestation,
                new CorrectCommand(operationKey, history_id, reason, attachment_id, null)));
    }
}
