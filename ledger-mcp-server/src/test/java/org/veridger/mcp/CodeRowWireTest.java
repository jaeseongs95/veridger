// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.read.CatalogService;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeState;
import org.veridger.mcp.tool.ReadOutputs;

/**
 * (the MCP side): {@code CodeView.state} is the enum {@link CodeState}; the row of {@code ledger_codes} still carries it on the wire
 * as the texts {@code ACTIVE} and {@code INACTIVE}, as before the enum.
 */
@VeridgerKind("UNIT")
class CodeRowWireTest {

    private static CatalogService.CodeView view(String code, CodeState state) {
        return new CatalogService.CodeView("ISSUE_CATEGORY", code, "이름", "Name", "설명", "Description", 10, state,
                CodeDirection.CANONICAL);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6574")
    @Test
    @DisplayName("the ledger_codes row of an active and of a retired code shows the state as ACTIVE and INACTIVE")
    void theRowShowsTheStateAsItsToken() {
        ReadOutputs.CodeRow active = ReadOutputs.codeRow(view("LIVE", CodeState.ACTIVE));
        ReadOutputs.CodeRow retired = ReadOutputs.codeRow(view("OLD", CodeState.INACTIVE));

        assertThat(active.state()).isEqualTo("ACTIVE");
        assertThat(retired.state()).isEqualTo("INACTIVE");
        assertThat(active.code()).isEqualTo("LIVE");
        assertThat(retired.code()).isEqualTo("OLD");
        assertThat(active.direction()).isEqualTo(CodeDirection.CANONICAL.token());
        assertThat(retired.nameKo()).isEqualTo("이름");
        assertThat(retired.sortOrder()).isEqualTo(10);
    }
}
