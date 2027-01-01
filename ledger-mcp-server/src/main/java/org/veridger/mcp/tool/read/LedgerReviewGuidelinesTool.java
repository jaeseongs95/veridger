// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.ReviewGuidelineReadService;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_review_guidelines}. */
@Component
@RequiredArgsConstructor
public class LedgerReviewGuidelinesTool implements ToolAdapter {

    private final ReviewGuidelineReadService guidelines;

    @Override
    public String toolName() {
        return "ledger_review_guidelines";
    }

    @McpTool(name = "ledger_review_guidelines", description = "tool.ledger_review_guidelines", generateOutputSchema = true)
    public ReadOutputs.ReviewGuidelines reviewGuidelines(
            @McpToolParam(description = "param.review_guidelines_part", required = false) @Nullable Integer part,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return ReadOutputs.reviewGuidelines(guidelines.part(_hostAttestation, part));
    }
}
