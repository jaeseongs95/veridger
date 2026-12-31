// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.files.ProcessAccount;
import org.veridger.hook.install.HookAutostart.AutostartEntry;
import org.veridger.hook.install.HookAutostart.SchedulerKind;
import org.veridger.hook.install.SystemHookAutostart.CommandOutput;

@VeridgerKind("UNIT")
class SystemHookAutostartTest {

    private static SystemHookAutostart.ExecutableLocator locatorOf(Map<String, Path> executables) {
        return name -> Optional.ofNullable(executables.get(name));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6962")
    @Test
    @DisplayName("on Windows the resident program is registered for the logon of this user alone, from a definition that is gone afterwards; the entry is queried and removed by its name")
    void schtasksArguments() throws IOException, InterruptedException {
        Path schtasks = Path.of("C:\\Windows\\System32\\schtasks.exe");
        List<List<String>> recorded = new ArrayList<>();
        List<Path> definitions = new ArrayList<>();
        List<String> tasks = new ArrayList<>();
        SystemHookAutostart autostart = new SystemHookAutostart(
                locatorOf(Map.of("schtasks.exe", schtasks)),
                (command, _) -> {
                    int definition = command.indexOf("/XML") + 1;
                    if (definition > 0) {
                        definitions.add(Path.of(command.get(definition)));
                        tasks.add(Files.readString(definitions.getLast(), StandardCharsets.UTF_16));
                        recorded.add(command.subList(0, definition));
                    } else {
                        recorded.add(command);
                    }
                    return new CommandOutput(0, "", false);
                });

        assertThat(autostart.kind()).isEqualTo(SchedulerKind.SCHTASKS);
        AutostartEntry entry = AutostartEntry.of(
                "Veridger Hook",
                List.of("C:\\Program Files\\Java\\bin\\java.exe", "-jar", "C:\\Program Files\\hook.jar"),
                Path.of("C:\\Program Files\\Veridger"),
                "Veridger hook");
        autostart.register(entry);
        assertThat(autostart.isRegistered("Veridger Hook")).isTrue();
        autostart.remove("Veridger Hook");

        assertThat(recorded).containsExactly(
                List.of(schtasks.toString(), "/Create", "/F", "/TN", "Veridger Hook", "/XML"),
                List.of(schtasks.toString(), "/Query", "/TN", "Veridger Hook"),
                List.of(schtasks.toString(), "/Delete", "/F", "/TN", "Veridger Hook"));
        String user = "<UserId>" + ProcessAccount.name().orElseThrow() + "</UserId>";
        assertThat(tasks).singleElement().extracting(task -> task.replaceAll(">\\s+<", "><")).asString()
                .contains("<LogonTrigger><Enabled>true</Enabled>" + user + "</LogonTrigger>")
                .contains(user + "<LogonType>InteractiveToken</LogonType><RunLevel>LeastPrivilege</RunLevel>")
                .contains("<Command>C:\\Program Files\\Java\\bin\\java.exe</Command>")
                .contains("<Arguments>-jar &quot;C:\\Program Files\\hook.jar&quot;</Arguments>")
                .contains("<Hidden>true</Hidden><ExecutionTimeLimit>PT0S</ExecutionTimeLimit>");
        assertThat(definitions).singleElement().satisfies(file -> assertThat(file.getParent()).doesNotExist());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6963")
    @Test
    @DisplayName("detects systemctl capability and builds exact user unit arguments")
    void systemdUserArguments() throws IOException, InterruptedException {
        Path systemctl = Path.of("/usr/bin/systemctl");
        List<List<String>> recorded = new ArrayList<>();
        SystemHookAutostart autostart = new SystemHookAutostart(
                locatorOf(Map.of("systemctl", systemctl)),
                (command, _) -> {
                    recorded.add(command);
                    return new CommandOutput(command.contains("is-enabled") ? 1 : 0, "", false);
                });

        assertThat(autostart.kind()).isEqualTo(SchedulerKind.SYSTEMD_USER);
        AutostartEntry entry = AutostartEntry.of(
                "veridger-hook", List.of("/usr/bin/java", "-jar", "/opt/hook.jar"),
                Path.of("/opt/veridger"), "Veridger hook");
        autostart.register(entry);
        assertThat(autostart.isRegistered("veridger-hook")).isFalse();
        autostart.remove("veridger-hook");

        assertThat(recorded).containsExactly(
                List.of(systemctl.toString(), "--user", "daemon-reload"),
                List.of(systemctl.toString(), "--user", "enable", "--now", "veridger-hook.service"),
                List.of(systemctl.toString(), "--user", "is-enabled", "veridger-hook.service"),
                List.of(systemctl.toString(), "--user", "disable", "--now", "veridger-hook.service"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6964")
    @Test
    @DisplayName("detects launchctl capability, requires definitionFile on register, and builds load/list/remove arguments")
    void launchdArguments() throws IOException, InterruptedException {
        Path launchctl = Path.of("/bin/launchctl");
        Path plist = Path.of("/Users/alice/Library/LaunchAgents/org.veridger.hook.plist").toAbsolutePath();
        List<List<String>> recorded = new ArrayList<>();
        SystemHookAutostart autostart = new SystemHookAutostart(
                locatorOf(Map.of("launchctl", launchctl)),
                (command, _) -> {
                    recorded.add(command);
                    return new CommandOutput(0, "", false);
                });

        assertThat(autostart.kind()).isEqualTo(SchedulerKind.LAUNCHD);
        Path workingDir = Path.of("/opt/veridger");
        AutostartEntry withoutFile = AutostartEntry.of(
                "org.veridger.hook", List.of("/usr/bin/java", "-jar", "/opt/hook.jar"),
                workingDir, "Veridger hook");
        assertThatThrownBy(() -> autostart.register(withoutFile)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("launchd registration requires an absolute definitionFile");
        // launchctl would read a relative name with a dash in front as an option
        AutostartEntry relativeFile = new AutostartEntry(
                "org.veridger.hook", List.of("/usr/bin/java", "-jar", "/opt/hook.jar"),
                workingDir, "Veridger hook", Path.of("-w"));
        assertThatThrownBy(() -> autostart.register(relativeFile)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("launchd registration requires an absolute definitionFile");
        assertThat(recorded).isEmpty();

        AutostartEntry withFile = new AutostartEntry(
                "org.veridger.hook", List.of("/usr/bin/java", "-jar", "/opt/hook.jar"),
                workingDir, "Veridger hook", plist);
        autostart.register(withFile);
        assertThat(autostart.isRegistered("org.veridger.hook")).isTrue();
        autostart.remove("org.veridger.hook");

        assertThat(recorded).containsExactly(
                List.of(launchctl.toString(), "load", "-w", plist.toString()),
                List.of(launchctl.toString(), "list", "org.veridger.hook"),
                List.of(launchctl.toString(), "remove", "org.veridger.hook"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6965")
    @Test
    @DisplayName("returns NONE when no scheduler executable is found and reports failures and timeouts")
    void noneAndErrorHandling(@TempDir Path emptyDir) throws IOException, InterruptedException {
        SystemHookAutostart missing = SystemHookAutostart.create(List.of(emptyDir),
                Thread.ofPlatform().daemon().factory());
        assertThat(missing.kind()).isEqualTo(SchedulerKind.NONE);
        assertThat(missing.isRegistered("veridger-hook")).isFalse();
        AutostartEntry entry = AutostartEntry.of(
                "veridger-hook", List.of("java", "-version"), emptyDir, "desc");
        assertThatThrownBy(() -> missing.register(entry)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> missing.remove("veridger-hook")).isInstanceOf(UnsupportedOperationException.class);
        SystemHookAutostart.ExecutableLocator systemctl = locatorOf(Map.of("systemctl", Path.of("/usr/bin/systemctl")));

        SystemHookAutostart failing = new SystemHookAutostart(
                systemctl,
                (_, _) -> new CommandOutput(2, "permission denied", false));
        assertThatThrownBy(() -> failing.register(entry)).isInstanceOf(IOException.class)
                .hasMessageContaining("permission denied");

        SystemHookAutostart timedOut = new SystemHookAutostart(
                systemctl,
                (_, _) -> new CommandOutput(-1, "", true));
        assertThatThrownBy(() -> timedOut.register(entry)).isInstanceOf(IOException.class)
                .hasMessageContaining("timed out");
        assertThatThrownBy(() -> timedOut.isRegistered("veridger-hook")).isInstanceOf(IOException.class)
                .hasMessageContaining("timed out");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6966")
    @ParameterizedTest
    @ValueSource(strings = {"", " ", "-flag", "--help", "a/b", "a\\b", " a", "../x",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"})
    @DisplayName("rejects unsafe autostart entry names")
    void rejectsUnsafeNames(String name) {
        assertThatThrownBy(() -> HookAutostart.validateName(name)).isInstanceOf(IllegalArgumentException.class);
    }
}
