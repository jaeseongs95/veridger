// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** (state folder): one resident program per key folder, found from the home folder and the key folder text. */
@VeridgerKind("UNIT")
class StateFolderTest {

    @TempDir
    Path home;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2465")
    @Test
    @DisplayName("the state folder is under <home>/.veridger/resident, named by 16 hex digits of the key folder text; the same text gives the same folder, another text another one, no variable the same as an empty one")
    void oneFolderPerKeyFolder() {
        StateFolder first = StateFolder.locate(home.toString(), "D:\\keys\\a");
        assertThat(first.directory().getParent()).isEqualTo(home.resolve(".veridger").resolve("resident"));
        assertThat(first.directory().getFileName().toString()).matches("[0-9a-f]{16}");
        assertThat(StateFolder.locate(home.toString(), "D:\\keys\\a")).isEqualTo(first);
        assertThat(StateFolder.locate(home.toString(), "D:\\keys\\b")).isNotEqualTo(first);
        assertThat(StateFolder.locate(home.toString(), null)).isEqualTo(StateFolder.locate(home.toString(), ""));
        // a relative or unusable key folder text names a folder too: the resident program answers it with the refusal of the key store
        assertThat(StateFolder.locate(home.toString(), "keys").directory().getFileName().toString()).matches("[0-9a-f]{16}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2464")
    @Test
    @DisplayName("the files of the state folder are fixed names inside it")
    void namesInsideTheFolder() {
        StateFolder state = StateFolder.locate(home.toString(), null);
        assertThat(state.addressFile().getParent()).isEqualTo(state.directory());
        assertThat(state.startupLock().getParent()).isEqualTo(state.directory());
        assertThat(state.instanceLock().getParent()).isEqualTo(state.directory());
        assertThat(state.logFile().getParent()).isEqualTo(state.directory());
        assertThat(state.connectionFile().getParent()).isEqualTo(state.directory());
        assertThat(java.util.Set.of(state.addressFile(), state.connectionFile(), state.startupLock(), state.instanceLock(),
                state.logFile())).hasSize(5);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7287")
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {" ", "home"})
    @DisplayName("a missing, blank or relative home folder is refused with a message (no folder is guessed relative to the working directory)")
    void refusesAnUnusableHome(@Nullable String userHome) {
        assertThatThrownBy(() -> StateFolder.locate(userHome, null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("the home folder of the account is not");
    }
}
