// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class DirectoryLinksTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-d22-4")
    @Test
    @DisplayName("a path that cmd.exe would read as more than a path makes no junction command, as link and as target")
    void noCommandForAPathThatCmdWouldActOn() throws IOException {
        Path cmd = Path.of("cmd.exe");
        Path plain = Path.of("plain folder (1)");

        assertThat(DirectoryLinks.junctionCommand(cmd, plain, plain)).endsWith("/J", plain.toString(), plain.toString());
        for (String name : new String[] { "a&b", "a^b", "a%PATH%", "a!b" }) {
            Path unsafe = Path.of(name);
            assertThatThrownBy(() -> DirectoryLinks.junctionCommand(cmd, unsafe, plain)).isInstanceOf(IOException.class)
                    .hasMessageContaining(name);
            assertThatThrownBy(() -> DirectoryLinks.junctionCommand(cmd, plain, unsafe)).isInstanceOf(IOException.class)
                    .hasMessageContaining(name);
        }
    }
}
