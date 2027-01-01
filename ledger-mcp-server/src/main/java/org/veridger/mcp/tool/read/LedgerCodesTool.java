// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool.read;

import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Component;
import org.veridger.application.read.CatalogService;
import org.veridger.application.read.McpCatalogReadService;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.StateGroup;
import org.veridger.mcp.tool.Choice;
import org.veridger.mcp.tool.ReadOutputs;
import org.veridger.mcp.tool.ToolAdapter;

/** MCP read tool {@code ledger_codes}. */
@Component
@RequiredArgsConstructor
public class LedgerCodesTool implements ToolAdapter {

    private final McpCatalogReadService reads;
    private final MessageSource messages;

    @Override
    public String toolName() {
        return "ledger_codes";
    }

    @McpTool(name = "ledger_codes", description = "tool.ledger_codes", generateOutputSchema = true)
    public ReadOutputs.CodeItems codes(
            @McpToolParam(description = "param.code_group", required = false)
            @Choice(from = {CodeGroup.class, StateGroup.class}) @Nullable String group,
            @McpToolParam(description = "param.include_inactive", required = false) @Nullable Boolean include_inactive,
            @McpToolParam(description = "param.max_rows", required = false) @Nullable Integer max_rows,
            @McpToolParam(description = "param.cursor", required = false) @Nullable String cursor,
            @McpToolParam(description = "param.host_attestation", required = false) @Nullable String _hostAttestation) {
        CatalogService.CodesWithStates answer = reads.codes(_hostAttestation,
                new CatalogService.CodesQuery(group, include_inactive, max_rows, cursor));
        ReadOutputs.Items<ReadOutputs.CodeRow> page = ReadOutputs.page(answer.page(), ReadOutputs::codeRow);
        return new ReadOutputs.CodeItems(page.items(), page.truncated(), page.nextCursor(),
                answer.states().stream().map(this::stateRow).toList());
    }

    private ReadOutputs.StateRow stateRow(CatalogService.KindState kindState) {
        StateGroup group = kindState.group();
        StateGroup.State state = kindState.state();
        String key = "state." + group.token() + "." + state.code() + ".";
        return new ReadOutputs.StateRow(group.token(), state.code(), text(key + "name", Locale.KOREAN),
                text(key + "name", Locale.ENGLISH), text(key + "meaning", Locale.KOREAN),
                text(key + "meaning", Locale.ENGLISH), state.closed(), state.next());
    }

    private String text(String key, Locale language) {
        return messages.getMessage(key, null, language);
    }
}
