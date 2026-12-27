// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.gate.ToolCall;
import org.veridger.domain.context.ToolScope;

/** SVC-GATE-42: the call that an attestation is checked against (no Spring, no database). */
@VeridgerKind("UNIT")
class ToolCallTest {

    private static final String TOOL = "ledger_save";
    private static final String DIGEST = "a".repeat(64);

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1372")
    @Test
    @DisplayName("SVC-GATE-42 (TXA-05): the call is read from the scope as one of three variants, never as null: outside a tool call, a tool without a digest, a tool with its digest; a digest without a tool is outside a tool call")
    void gate42_currentIsOneOfThreeVariants() {
        assertThat(ToolCall.current()).isEqualTo(new ToolCall.Outside());
        ScopedValue.where(ToolScope.TOOL_NAME, TOOL)
                .run(() -> assertThat(ToolCall.current()).isEqualTo(new ToolCall.Named(TOOL)));
        ScopedValue.where(ToolScope.TOOL_NAME, TOOL).where(ToolScope.ARGUMENTS_DIGEST, DIGEST)
                .run(() -> assertThat(ToolCall.current()).isEqualTo(new ToolCall.Digested(TOOL, DIGEST)));
        ScopedValue.where(ToolScope.ARGUMENTS_DIGEST, DIGEST)
                .run(() -> assertThat(ToolCall.current()).isEqualTo(new ToolCall.Outside()));
    }

}
