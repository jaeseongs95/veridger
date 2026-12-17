// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.context;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

/** The tool and digest of the call in progress. */
class ToolScopeTest {

    private static final String DIGEST = "a".repeat(64);

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ToolScopeTest.outsideACall()")
    @DisplayName("Outside a tool call the tool and the digest are empty")
    void outsideACall() {
        assertThat(ToolScope.current()).isEmpty();
        assertThat(ToolScope.argumentsDigest()).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ToolScopeTest.insideACall()")
    @DisplayName("Inside a tool call with a tool and a digest both are present")
    void insideACall() {
        ScopedValue.where(ToolScope.TOOL_NAME, "ledger_save").where(ToolScope.ARGUMENTS_DIGEST, DIGEST).run(() -> {
            assertThat(ToolScope.current()).contains("ledger_save");
            assertThat(ToolScope.argumentsDigest()).contains(DIGEST);
        });
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ToolScopeTest.aCallWithoutADigest()")
    @DisplayName("Inside a tool call whose arguments have no digest (a call without attestation) the tool is present and the digest is empty")
    void aCallWithoutADigest() {
        ScopedValue.where(ToolScope.TOOL_NAME, "ledger_save").where(ToolScope.ARGUMENTS_DIGEST, (String) null).run(() -> {
            assertThat(ToolScope.current()).contains("ledger_save");
            assertThat(ToolScope.argumentsDigest()).isEmpty();
        });
    }
}
