// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.WhoamiService;
import org.veridger.domain.rule.Channel;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write-channel identity tool {@code ledger_whoami}. */
@Component
@RequiredArgsConstructor
public class LedgerWhoamiTool implements ToolAdapter {

    private final WhoamiService whoami;

    @Override
    public String toolName() {
        return "ledger_whoami";
    }

    @McpTool(name = "ledger_whoami", description = "tool.ledger_whoami", generateOutputSchema = true)
    public WriteOutputs.Whoami whoami(
            @McpToolParam(description = "param.whoami_project", required = false) @Nullable String project,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WriteOutputs.of(whoami.whoami(_hostAttestation, Channel.AUTHOR, project));
    }
}
