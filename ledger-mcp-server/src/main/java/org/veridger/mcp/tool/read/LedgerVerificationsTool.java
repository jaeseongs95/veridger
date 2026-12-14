// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpQueryReadService;
import org.veridger.application.read.VerificationReadService;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.VerificationShow;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.VerificationOutputs;

/** MCP read tool {@code ledger_verifications}: verification records and waived completions, newest first. */
@Component
public class LedgerVerificationsTool implements ToolAdapter {

    private final McpQueryReadService reads;

    public LedgerVerificationsTool(McpQueryReadService reads) {
        this.reads = reads;
    }

    @Override
    public String toolName() {
        return "ledger_verifications";
    }

    @McpTool(name = "ledger_verifications", description = "tool.ledger_verifications", generateOutputSchema = true)
    public VerificationOutputs.Page verifications(
            @McpToolParam(description = "param.project", required = false) String project,
            @McpToolParam(description = "param.verification_target_id", required = false) String target_id,
            @McpToolParam(description = "param.verification_target_kind", required = false)
            @Choice(from = DeliverableTarget.class) String target_kind,
            @McpToolParam(description = "param.verification_show", required = false)
            @Choice(from = VerificationShow.class) String show,
            @McpToolParam(description = "param.verification_actor", required = false) String actor,
            @McpToolParam(description = "param.recorded_from", required = false) String recorded_from,
            @McpToolParam(description = "param.recorded_until", required = false) String recorded_until,
            @McpToolParam(description = "param.latest_only", required = false) Boolean latest_only,
            @McpToolParam(description = "param.max_rows", required = false) Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return VerificationOutputs.page(reads.verifications(_hostAttestation, new VerificationReadService.Query(project,
                target_id, target_kind, show, actor, recorded_from, recorded_until, max_rows, cursor,
                Boolean.TRUE.equals(latest_only))));
    }
}
