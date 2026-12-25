// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.Console;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.FailureException;
import org.veridger.servertool.ServerErrorCode;

@VeridgerKind("UNIT")
class ConsoleSecretInputTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6386")
    @Test
    @DisplayName("SEC-003 without an interactive terminal (piped stdin or no Console) the input is refused instead of read")
    void sec003_refusesWhenNotATerminal() {
        Console console = System.console();
        assumeFalse(console != null && console.isTerminal(), "test JVM is attached to a terminal");

        assertThatThrownBy(() -> new ConsoleSecretInput().read("prompt"))
                .isInstanceOfSatisfying(FailureException.class, e -> assertThat(e.code()).isEqualTo(ServerErrorCode.NO_CONSOLE));
    }
}
