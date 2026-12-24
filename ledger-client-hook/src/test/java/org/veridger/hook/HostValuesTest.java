// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.StandardEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What the installer reads from the environment of the user. */
@VeridgerKind("UNIT")
class HostValuesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7296")
    @Test
    @DisplayName("the installer finds PATH and the Windows folder under the names that Windows gives them (Path, windir)")
    void windowsNamesOfVariables() {
        assertThat(Main.hostValues(new WindowsEnvironment()))
                .containsEntry("PATH", "C:\\Tools")
                .containsEntry("WINDIR", "C:\\Windows")
                .doesNotContainKey("SHELL");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7297")
    @Test
    @DisplayName("where two variables differ only in case, as Linux allows, the installer takes the one with the exact name")
    void exactNameFirst() {
        assertThat(Main.hostValues(new LinuxEnvironment())).containsEntry("PATH", "/usr/bin");
    }

    private static final class WindowsEnvironment extends StandardEnvironment {
        @Override
        public Map<String, Object> getSystemEnvironment() {
            return Map.of("Path", "C:\\Tools", "windir", "C:\\Windows");
        }
    }

    private static final class LinuxEnvironment extends StandardEnvironment {
        @Override
        public Map<String, Object> getSystemEnvironment() {
            return Map.of("path", "/home/user/notes", "PATH", "/usr/bin");
        }
    }
}
