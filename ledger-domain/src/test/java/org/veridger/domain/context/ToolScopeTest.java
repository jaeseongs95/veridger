// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.context;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The tool and digest of the call in progress. */
@VeridgerKind("UNIT")
class ToolScopeTest {

    private static final String DIGEST = "a".repeat(64);

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2216")
    @DisplayName("Outside a tool call the tool and the digest are empty")
    void outsideACall() {
        assertThat(ToolScope.current()).isEmpty();
        assertThat(ToolScope.argumentsDigest()).isEmpty();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2215")
    @DisplayName("Inside a tool call with a tool and a digest both are present")
    void insideACall() {
        ScopedValue.where(ToolScope.TOOL_NAME, "ledger_save").where(ToolScope.ARGUMENTS_DIGEST, DIGEST).run(() -> {
            assertThat(ToolScope.current()).contains("ledger_save");
            assertThat(ToolScope.argumentsDigest()).contains(DIGEST);
        });
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2217")
    @DisplayName("Inside a tool call whose arguments have no digest (a call without attestation) the tool is present and the digest is empty")
    void aCallWithoutADigest() {
        ScopedValue.where(ToolScope.TOOL_NAME, "ledger_save").where(ToolScope.ARGUMENTS_DIGEST, null).run(() -> {
            assertThat(ToolScope.current()).contains("ledger_save");
            assertThat(ToolScope.argumentsDigest()).isEmpty();
        });
    }
}
