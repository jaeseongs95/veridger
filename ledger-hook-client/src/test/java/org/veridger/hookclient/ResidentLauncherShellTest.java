// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** {@link ResidentLauncher#hasPosixShell}: only an absolute path of this file system is the shell of the host. */
@VeridgerKind("UNIT")
class ResidentLauncherShellTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7284")
    @Test
    @DisplayName("an executable file named by a path that is not absolute is no POSIX shell of the host; the same file by its absolute path is one")
    void onlyAnAbsolutePathIsTheShellOfTheHost() throws IOException {
        Path java = Path.of(ProcessHandle.current().info().command().orElseThrow());
        // a path read against the current folder, as /bin/sh is read against the current drive where the file system has drives
        Path relative = Path.of("build", "tmp", "posix-shell-probe-" + ProcessHandle.current().pid());
        Files.createDirectories(relative.getParent());
        Files.copy(java, relative, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING);
        try {
            assertThat(Files.isExecutable(relative)).as("the copy is executable").isTrue();
            assertThat(ResidentLauncher.hasPosixShell(relative)).isFalse();
            assertThat(ResidentLauncher.hasPosixShell(relative.toAbsolutePath())).isTrue();
        } finally {
            Files.deleteIfExists(relative);
        }
    }
}
