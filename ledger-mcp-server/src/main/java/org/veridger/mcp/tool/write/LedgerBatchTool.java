// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.BatchService;
import org.veridger.mcp.tool.BatchOp;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_batch}. */
@Component
@RequiredArgsConstructor
public class LedgerBatchTool implements ToolAdapter {

    private final BatchService batch;

    @Override
    public String toolName() {
        return "ledger_batch";
    }

    @McpTool(name = "ledger_batch", description = "tool.ledger_batch", generateOutputSchema = true)
    public WriteOutputs.Batched batch(
            @McpToolParam(description = "param.ops") List<BatchOp> ops,
            @McpToolParam(description = "param.batch_default_reason", required = false) @Nullable String default_reason,
            @McpToolParam(description = "param.batch_operation_key") String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WriteOutputs.of(batch.batch(_hostAttestation, operationKey, BatchOp.inputs(ops, default_reason)));
    }
}
