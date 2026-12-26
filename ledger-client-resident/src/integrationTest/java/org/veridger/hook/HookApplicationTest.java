// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The command line of the resident program ({@link Main}). */
@VeridgerKind("INT")
@ResourceLock(HookBeans.LOGGING_OF_THE_JVM)
class HookApplicationTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9352")
    @ParameterizedTest
    @ValueSource(strings = {"--unknown-flag", "claude", "start"})
    @DisplayName("a command line that is not start with a state folder and a build is exit 2")
    void anotherCommandLineIsRefused(String word) {
        assertThat(Main.run(word)).isEqualTo(2);
    }
}
