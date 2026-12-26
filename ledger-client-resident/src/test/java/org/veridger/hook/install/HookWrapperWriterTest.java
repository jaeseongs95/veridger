// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.install.HookWrapperWriter.WrapperKind;

@VeridgerKind("UNIT")
class HookWrapperWriterTest {

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6949")
    @Test
    @DisplayName("renders POSIX wrapper with single-quoted shell words for spaces, apostrophes, and dollar signs")
    void rendersPosixWrapper() {
        String text = HookWrapperWriter.render(
                WrapperKind.POSIX,
                "18.0.0",
                "/opt/my java/bin/java",
                "/home/alice/it's$dir/veridger-cli/18.0.0/ledger-cli.jar");

        assertThat(text).startsWith("#!/bin/sh\n")
                .contains("# Written by ledger-client-hook install-hook")
                .contains("18.0.0")
                .contains("exec '/opt/my java/bin/java' -jar '/home/alice/it'\\''s$dir/veridger-cli/18.0.0/ledger-cli.jar' \"$@\"\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6950")
    @Test
    @DisplayName("renders Windows cmd wrapper doubling percent signs with CRLF line endings")
    void rendersWindowsCmdWrapper() {
        String text = HookWrapperWriter.render(
                WrapperKind.WINDOWS_CMD,
                "18.0.0",
                "C:\\Program Files\\Java 100%\\bin\\java.exe",
                "C:\\Users\\a%b\\veridger-cli\\18.0.0\\ledger-cli.jar");

        assertThat(text).isEqualTo("""
                @echo off
                rem Written by ledger-client-hook install-hook: runs the ledger-cli.jar of the installation 18.0.0 with the Java of that installation. The next run of the installer replaces this file.
                "C:\\Program Files\\Java 100%%\\bin\\java.exe" -jar "C:\\Users\\a%%b\\veridger-cli\\18.0.0\\ledger-cli.jar" %*
                exit /b %ERRORLEVEL%
                """.replace("\n", "\r\n"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6951")
    @Test
    @DisplayName("rejects double quotes in cmd wrapper paths and control breaks in both formats")
    void rejectsUnsafeWrapperArguments() {
        assertThatThrownBy(() -> HookWrapperWriter.escapeCmdQuoted("C:\\bad\"path\\java.exe"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("double quotes");
        assertThatThrownBy(() -> HookWrapperWriter.render(
                WrapperKind.WINDOWS_CMD, "18.0.0", "java\necho pwn", "ledger-cli.jar"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> HookWrapperWriter.render(
                WrapperKind.POSIX, "18.0\n.0", "/usr/bin/java", "/opt/ledger-cli.jar"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6952")
    @Test
    @DisplayName("backs up unrecognized existing file and replaces managed wrapper without extra backup")
    void backupAndReplaceBehavior() throws IOException {
        Path binDir = Files.createDirectories(temp.resolve("bin"));
        Path wrapper = binDir.resolve("ledger-cli");
        Files.writeString(wrapper, "#!/bin/sh\necho custom\n", StandardCharsets.UTF_8);
        Path javaExe = Path.of("/usr/bin/java");

        HookWrapperWriter.WriteResult first = HookWrapperWriter.write(
                WrapperKind.POSIX, StandardCharsets.UTF_8, binDir, "18.0.0",
                javaExe, Path.of("/opt/ledger-cli.jar"));
        assertThat(first.backedUpExisting()).isTrue();
        assertThat(Files.readString(binDir.resolve("ledger-cli.backup"), StandardCharsets.UTF_8))
                .contains("echo custom");

        HookWrapperWriter.WriteResult second = HookWrapperWriter.write(
                WrapperKind.POSIX, StandardCharsets.UTF_8, binDir, "18.1.0",
                javaExe, Path.of("/opt/v2/ledger-cli.jar"));
        assertThat(second.backedUpExisting()).isFalse();
        assertThat(Files.readString(wrapper, StandardCharsets.UTF_8)).contains("18.1.0");

        Path cmdWrapper = binDir.resolve("ledger-cli.cmd");
        Files.writeString(cmdWrapper, "@echo off\r\nrem Written by deploy\\install-hook.cmd: old\r\n",
                StandardCharsets.UTF_8);
        HookWrapperWriter.WriteResult cmdResult = HookWrapperWriter.write(
                WrapperKind.WINDOWS_CMD, StandardCharsets.UTF_8, binDir, "18.1.0",
                Path.of("C:\\Java\\java.exe"), Path.of("C:\\cli\\ledger-cli.jar"));
        assertThat(cmdResult.backedUpExisting()).isFalse();
        assertThat(binDir.resolve("ledger-cli.cmd.backup")).doesNotExist();
        assertThat(Files.readString(cmdWrapper, StandardCharsets.UTF_8)).contains("18.1.0");
    }
}
