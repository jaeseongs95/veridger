// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.write;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.mcp.tool.CommonCode;
import org.veridger.mcp.tool.ToolAdapter;
import org.veridger.mcp.tool.WriteOutputs;

/** MCP write tool {@code ledger_link}. */
@Component
public class LedgerLinkTool implements ToolAdapter {

    private final LinkService link;

    public LedgerLinkTool(LinkService link) {
        this.link = link;
    }

    @Override
    public String toolName() {
        return "ledger_link";
    }

    @McpTool(name = "ledger_link", description = "tool.ledger_link", generateOutputSchema = true)
    public WriteOutputs.Linked link(
            @McpToolParam(description = "param.kind", required = true)
            @CommonCode(group = CodeGroup.RELATION_KIND,
                    fixed = {"issue_task", "issue_spec", "spec_task", "criterion_task", "criterion_issue",
                        "criterion_spec", "issue_rule", "test_case_milestone"}) String kind,
            @McpToolParam(description = "param.link_a", required = true) String a,
            @McpToolParam(description = "param.link_b", required = true) String b,
            @McpToolParam(description = "param.reason", required = true) String reason,
            @McpToolParam(description = "param.remove", required = false) Boolean remove,
            @McpToolParam(description = "param.operation_key", required = true) String operationKey,
            @McpToolParam(description = "param.host_attestation", required = false) String _hostAttestation) {
        return WriteOutputs.linked(link.link(_hostAttestation,
                new LinkCommand(operationKey, kind, a, b, reason, remove)));
    }
}
