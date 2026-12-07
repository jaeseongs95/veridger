// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.VerificationReadService;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.VerificationOutputs;

/** MCP read tool {@code ledger_verification}: one verification record with its check items, evidence and retraction. */
@Component
public class LedgerVerificationTool implements ToolAdapter {

    private final VerificationReadService verifications;

    public LedgerVerificationTool(VerificationReadService verifications) {
        this.verifications = verifications;
    }

    @Override
    public String toolName() {
        return "ledger_verification";
    }

    @McpTool(name = "ledger_verification", description = "tool.ledger_verification", generateOutputSchema = true)
    public VerificationOutputs.Verification verification(
            @McpToolParam(description = "param.verification_id", required = true) String id) {
        return VerificationOutputs.verification(verifications.detail(id));
    }
}
