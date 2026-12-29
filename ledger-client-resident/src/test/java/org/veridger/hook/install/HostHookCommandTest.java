// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.Client;
import org.veridger.hook.install.HookInstallEnvironment.CommandStyle;

@VeridgerKind("UNIT")
class HostHookCommandTest {

    private static final String FLAGS = "-XX:+UseSerialGC -XX:TieredStopAtLevel=1 -XX:-UsePerfData -Xlog:disable";

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6953")
    @Test
    @DisplayName("Claude Code gets a program and its arguments with the paths as they are, whatever the shells of the host")
    void claudeStartsWithoutShell() {
        String java = "C:\\Program Files\\100%\\java.exe";
        String jar = "C:\\it's $HOME & co\\ledger-client-hook.jar";
        for (CommandStyle style : CommandStyle.values()) {
            HostHookCommand command = HostHookCommand.forHost(style, java, jar, Client.CLAUDE);
            assertThat(command.command()).isEqualTo(java);
            assertThat(command.arguments()).containsExactly("-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-XX:-UsePerfData",
                    "-Xlog:disable", "-jar", jar, "claude");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6954")
    @Test
    @DisplayName("a POSIX shell gets plain words as they are and every other path in single quotes")
    void posixLine() {
        assertThat(HostHookCommand.forHost(CommandStyle.POSIX_SHELL, "/usr/bin/java", "/opt/my app/it's$here/h.jar", Client.CODEX))
                .isEqualTo(new HostHookCommand(
                        "/usr/bin/java " + FLAGS + " -jar '/opt/my app/it'\\''s$here/h.jar' codex", List.of()));
        assertThat(HostHookCommand.posixWord("")).isEqualTo("''");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6955")
    @Test
    @DisplayName("PowerShell gets both paths as literals, with each character doubled that ends a literal")
    void powerShellLine() {
        assertThat(HostHookCommand.forHost(CommandStyle.WINDOWS_SHELLS,
                "C:\\Java 25\\java.exe", "C:\\it's ‘a’ ‚b‛ $x\\h.jar", Client.CODEX))
                .isEqualTo(new HostHookCommand("& 'C:/Java 25/java.exe' " + FLAGS
                        + " -jar 'C:/it''s ‘‘a’’ ‚‚b‛‛ $x/h.jar' codex; exit $LASTEXITCODE", List.of()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6956")
    @Test
    @DisplayName("cmd.exe gets both paths in double quotes")
    void cmdLine() {
        assertThat(HostHookCommand.forHost(CommandStyle.WINDOWS_SHELLS,
                "C:\\Program Files (x86)\\java.exe", "C:\\a & b\\h.jar", Client.ANTIGRAVITY))
                .isEqualTo(new HostHookCommand(
                        "\"C:/Program Files (x86)/java.exe\" " + FLAGS + " -jar \"C:/a & b/h.jar\" antigravity", List.of()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6957")
    @ParameterizedTest
    @ValueSource(strings = {"C:\\100%\\x", "C:\\%PATH%\\x", "C:\\a\"b\\x", "C:\\!PATH!\\x"})
    @DisplayName("a path that cmd.exe would read as more than a path is refused, for Java and for the jar")
    void cmdRefusesPath(String path) {
        assertThatThrownBy(() -> HostHookCommand.cmdLine(path, "C:\\h.jar", Client.ANTIGRAVITY))
                .isInstanceOf(HookInstallException.class).hasMessageContaining(path);
        assertThatThrownBy(() -> HostHookCommand.cmdLine("C:\\java.exe", path, Client.ANTIGRAVITY))
                .isInstanceOf(HookInstallException.class).hasMessageContaining(path);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6958")
    @ParameterizedTest
    @ValueSource(strings = {"/a\nb", "/a\rb", "/a\0b"})
    @DisplayName("a path with a line break or a NUL character is refused in every form")
    void lineBreakIsRefused(String path) {
        for (CommandStyle style : CommandStyle.values()) {
            for (Client client : Client.values()) {
                assertThatThrownBy(() -> HostHookCommand.forHost(style, "/java", path, client))
                        .as("%s %s", style, client).isInstanceOf(IllegalArgumentException.class);
            }
        }
    }
}
