// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import org.veridger.application.read.CatalogService;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_codes}. */
@Component
public class LedgerCodesTool implements ToolAdapter {

    private final CatalogService catalog;

    public LedgerCodesTool(CatalogService catalog) {
        this.catalog = catalog;
    }

    @Override
    public String toolName() {
        return "ledger_codes";
    }

    @McpTool(name = "ledger_codes", description = "tool.ledger_codes", generateOutputSchema = true)
    public ReadOutputs.Items<ReadOutputs.CodeRow> codes(
            @McpToolParam(description = "param.code_group", required = false)
            @Choice(from = CodeGroup.class) String group,
            @McpToolParam(description = "param.include_inactive", required = false) Boolean include_inactive,
            @McpToolParam(description = "param.max_rows", required = false) Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) String cursor) {
        return ReadOutputs.page(catalog.codes(new CatalogService.CodesQuery(group, include_inactive, max_rows,
                cursor)), ReadOutputs::codeRow);
    }
}
