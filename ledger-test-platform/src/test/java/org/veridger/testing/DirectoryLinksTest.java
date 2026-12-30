// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class DirectoryLinksTest {

    @TempDir
    Path tmp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8674")
    @Test
    @DisplayName("when the junction fails too, the error keeps the refusal of the symbolic link as its cause and what the shell printed")
    void aFailedJunctionKeepsBothReasons() throws IOException {
        Path shell = failingShell();
        FileSystemException refused = new FileSystemException("link", null, "a symbolic link needs a privilege");

        assertThatThrownBy(() -> DirectoryLinks.createJunction(shell, tmp.resolve("link"), tmp, refused))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("mklink /J failed (3)")
                .hasMessageContaining("printed-by-the-shell")
                .hasCause(refused);
    }

    /** A program that stands for cmd.exe: it prints a line and fails, as a script of the shell that this host has. */
    private Path failingShell() throws IOException {
        if (!HostShells.hasPosixShell()) {
            return Files.writeString(tmp.resolve("failing.cmd"), "@echo off\r\necho printed-by-the-shell\r\nexit /b 3\r\n",
                    StandardCharsets.UTF_8);
        }
        Path script = Files.writeString(tmp.resolve("failing.sh"), "#!/bin/sh\necho printed-by-the-shell\nexit 3\n",
                StandardCharsets.UTF_8);
        return Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwx------"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8365")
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
