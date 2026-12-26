// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.install.HookAutostart.AutostartEntry;
import org.veridger.hook.install.HookAutostart.SchedulerKind;

@VeridgerKind("UNIT")
class HookAutostartFilesTest {

    @TempDir
    Path temp;

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6802")
    @Test
    @DisplayName("neither the systemd unit nor the launchd property list is written with a control character or half a character")
    void refusesCharactersThatBreakTheFile() {
        for (String jar : List.of("/opt/a\nb.jar", "/opt/a\u0001b.jar", "/opt/a\u007Fb.jar", "/opt/a\uD800b.jar", "/opt/a\uFFFEb.jar")) {
            assertThatThrownBy(() -> HookAutostartFiles.renderSystemdUnit("/usr/bin/java", List.of(), jar))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("a value of a service file");
            assertThatThrownBy(() -> HookAutostartFiles.renderLaunchdPlist(HookAutostartFiles.AUTOSTART_LABEL, "/usr/bin/java",
                    List.of(), jar)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("a value of a service file");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6803")
    @Test
    @DisplayName("renders systemd user unit with escaped ExecStart and ExecStop lines")
    void rendersSystemdUnit() {
        String unit = HookAutostartFiles.renderSystemdUnit(
                "/opt/100%$java/bin/java",
                HookInstallWorkflow.JVM_FLAGS,
                "/home/alice/my dir/ledger-client-hook.jar");

        assertThat(unit)
                .contains("[Unit]")
                .contains("Description=" + HookAutostartFiles.DESCRIPTION)
                .contains("Type=oneshot")
                .contains("RemainAfterExit=yes")
                .contains("TimeoutStartSec=120")
                .contains("KillMode=process")
                .contains("ExecStart=\"/opt/100%%$$java/bin/java\" \"-XX:+UseSerialGC\" \"-XX:TieredStopAtLevel=1\" "
                        + "\"-XX:-UsePerfData\" \"-Xlog:disable\" \"-jar\" "
                        + "\"/home/alice/my dir/ledger-client-hook.jar\" start\n")
                .contains("ExecStop=\"/opt/100%%$$java/bin/java\" \"-XX:+UseSerialGC\" \"-XX:TieredStopAtLevel=1\" "
                        + "\"-XX:-UsePerfData\" \"-Xlog:disable\" \"-jar\" "
                        + "\"/home/alice/my dir/ledger-client-hook.jar\" stop\n")
                .contains("WantedBy=default.target");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6804")
    @Test
    @DisplayName("renders launchd plist with XML-escaped arguments and AbandonProcessGroup")
    void rendersLaunchdPlist() {
        String plist = HookAutostartFiles.renderLaunchdPlist(
                HookAutostartFiles.AUTOSTART_LABEL,
                "/opt/a&b/java",
                HookInstallWorkflow.JVM_FLAGS,
                "/Users/alice/<hook>/ledger-client-hook.jar");

        assertThat(plist)
                .startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .contains("<key>Label</key><string>" + HookAutostartFiles.AUTOSTART_LABEL + "</string>")
                .contains("<string>/opt/a&amp;b/java</string>")
                .contains("<string>/Users/alice/&lt;hook&gt;/ledger-client-hook.jar</string>")
                .contains("<string>start</string>")
                .contains("<key>RunAtLoad</key><true/>")
                .contains("<key>AbandonProcessGroup</key><true/>");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6805")
    @Test
    @DisplayName("writes and deletes definition files without creating absent parents on delete")
    void writesAndDeletesFiles() throws IOException {
        Path configDir = temp.resolve("config");
        Path homeDir = temp.resolve("home");
        Path javaExe = Path.of("/usr/bin/java");
        Path hookJar = Path.of("/opt/hook.jar");
        Path unit = HookAutostartFiles.writeSystemdUnit(
                configDir, javaExe, HookInstallWorkflow.JVM_FLAGS, hookJar);
        assertThat(Files.readString(unit, StandardCharsets.UTF_8)).contains("[Service]");

        Path plist = HookAutostartFiles.writeLaunchdPlist(
                homeDir, HookAutostartFiles.AUTOSTART_LABEL, javaExe,
                HookInstallWorkflow.JVM_FLAGS, hookJar);
        assertThat(Files.readString(plist, StandardCharsets.UTF_8)).contains("<plist version=\"1.0\">");

        HookAutostartFiles.deleteIfExists(unit);
        HookAutostartFiles.deleteIfExists(plist);
        assertThat(unit).doesNotExist();
        assertThat(plist).doesNotExist();

        Path missingDir = temp.resolve("never-created");
        HookAutostartFiles.deleteIfExists(missingDir.resolve("unit.service"));
        assertThat(missingDir).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6806")
    @Test
    @DisplayName("builds AutostartEntry with safe names and prefers sibling javaw.exe for SCHTASKS")
    void buildsEntriesAndPrefersJavaw() throws IOException {
        Path javaBin = Files.createDirectories(temp.resolve("jdk").resolve("bin"));
        Path javaExe = javaBin.resolve("java.exe");
        Path javawExe = javaBin.resolve("javaw.exe");
        Files.writeString(javaExe, "java", StandardCharsets.UTF_8);
        Files.writeString(javawExe, "javaw", StandardCharsets.UTF_8);
        Path hookJar = Path.of("hook.jar");

        AutostartEntry schtasks = HookAutostartFiles.buildEntry(
                SchedulerKind.SCHTASKS, javaExe, List.of("-Xlog:disable"),
                hookJar, temp, null);
        assertThat(schtasks.name()).as("the name of the task of earlier releases, which the new one replaces")
                .isEqualTo("Veridger Hook Resident");
        assertThat(schtasks.command().getFirst()).isEqualTo(javawExe.toString());

        AutostartEntry launchd = HookAutostartFiles.buildEntry(
                SchedulerKind.LAUNCHD, javaExe, List.of("-Xlog:disable"),
                hookJar, temp, temp.resolve("agent.plist"));
        assertThat(launchd.name()).isEqualTo(HookAutostartFiles.AUTOSTART_LABEL);
        assertThat(launchd.command().getFirst()).isEqualTo(javaExe.toString());
        assertThat(launchd.definitionFile()).isEqualTo(temp.resolve("agent.plist"));
    }
}
