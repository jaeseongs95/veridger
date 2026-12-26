// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import lombok.RequiredArgsConstructor;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.domain.workrule.ExportLanguage;
import org.veridger.domain.workrule.WorkRuleFormat;
import org.veridger.domain.workrule.WorkRulePhase;
import org.veridger.domain.workrule.WorkRuleRole;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WorkRuleOutputs;

/** MCP read tool {@code ledger_rules}. */
@Component
@RequiredArgsConstructor
public class LedgerRulesTool implements ToolAdapter {

    private final McpCatalogReadService reads;

    @Override
    public String toolName() {
        return "ledger_rules";
    }

    @McpTool(name = "ledger_rules", description = "tool.ledger_rules", generateOutputSchema = true)
    public WorkRuleOutputs.Rules readRules(
            @McpToolParam(description = "param.rules_project") String project,
            @McpToolParam(description = "param.rules_phase", required = false)
            @Choice(from = WorkRulePhase.class) String phase,
            @McpToolParam(description = "param.rules_role", required = false)
            @Choice(from = WorkRuleRole.class) String role,
            @McpToolParam(description = "param.rules_include_text", required = false) Boolean include_text,
            @McpToolParam(description = "param.rules_since_rev", required = false) Long since_rev,
            @McpToolParam(description = "param.rules_format", required = false)
            @Choice(from = WorkRuleFormat.class) String format,
            @McpToolParam(description = "param.rules_lang", required = false)
            @Choice(from = ExportLanguage.class) String lang,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WorkRuleOutputs.rules(reads.rules(_hostAttestation, project, phase, role, include_text, since_rev,
                format, lang));
    }
}
