// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.VerifiedDetailService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_task}. */
@Component
public class LedgerTaskTool implements ToolAdapter {

    private final VerifiedDetailService detail;

    public LedgerTaskTool(VerifiedDetailService detail) {
        this.detail = detail;
    }

    @Override
    public String toolName() {
        return "ledger_task";
    }

    @McpTool(name = "ledger_task", description = "tool.ledger_task", generateOutputSchema = true)
    public ReadOutputs.Task task(@McpToolParam(description = "param.task_id", required = true) String id) {
        return ReadOutputs.task(detail.task(id));
    }
}
