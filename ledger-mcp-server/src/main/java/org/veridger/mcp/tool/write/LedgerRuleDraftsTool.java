// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.workrule.RuleDraftsService;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WorkRuleOutputs;

/** MCP signed-read tool {@code ledger_rule_drafts} for delegated {@code rule_publish} reviewers and for the proposer of a rule. */
@Component
@RequiredArgsConstructor
public class LedgerRuleDraftsTool implements ToolAdapter {

    private final RuleDraftsService drafts;

    @Override
    public String toolName() {
        return "ledger_rule_drafts";
    }

    @McpTool(name = "ledger_rule_drafts", description = "tool.ledger_rule_drafts", generateOutputSchema = true)
    public WorkRuleOutputs.RuleDrafts readDrafts(
            @McpToolParam(description = "param.rule_project_id") String project_id,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        return WorkRuleOutputs.drafts(drafts.drafts(_hostAttestation, project_id));
    }
}
