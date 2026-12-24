// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What the installer takes from the environment of the user. */
@VeridgerKind("UNIT")
class HookInstallBootstrapTest {

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6925")
    @Test
    @DisplayName("an entry of PATH that is quoted, relative, empty or no path is left out, and the others keep their order")
    void leavesOutUnusableEntriesOfPath() {
        Path first = temp.resolve("first");
        Path second = temp.resolve("second bin");
        String path = String.join(File.pathSeparator, "\"" + first + "\"", first.toString(), "", " ", "relative", ".",
                "a\0b", temp.resolve("NUL").toString(), " " + second + " ", "\"");

        assertThat(HookInstallBootstrap.splitPathEntries(path)).containsExactly(first, second);
        assertThat(HookInstallBootstrap.splitPathEntries("")).isEqualTo(List.of());
    }
}
