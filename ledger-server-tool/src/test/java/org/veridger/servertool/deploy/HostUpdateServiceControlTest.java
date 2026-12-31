// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

@VeridgerKind("UNIT")
class HostUpdateServiceControlTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7412")
    @Test
    @DisplayName("selects WinSW wrappers when both plain executables exist and skips stopping already-stopped service")
    void usesWinswWrappersWhenPresent(@TempDir Path lib) throws Exception {
        Files.writeString(lib.resolve("veridger.exe"), "stub");
        Files.writeString(lib.resolve("veridger-admin.exe"), "stub");

        List<List<String>> calls = Collections.synchronizedList(new ArrayList<>());
        SystemHostUpdateServiceControl control = new SystemHostUpdateServiceControl(
                winswWithAStoppedAdmin(calls), lib, List.of(), lib.resolve("sc.exe"));

        control.stopServices("veridger", "veridger-admin");
        control.startServices("veridger", "veridger-admin");
        HostUpdateServiceControl.ServiceState state = control.queryState("veridger");

        assertThat(state.phase()).isEqualTo(HostUpdateServiceControl.Phase.ACTIVE);
        String sc = lib.resolve("sc.exe").toString();
        String mcp = lib.resolve("veridger.exe").toString();
        String admin = lib.resolve("veridger-admin.exe").toString();
        assertThat(calls).hasSize(14);
        // held before a status is asked: a stopped service whose restart is due does not start
        assertThat(calls.subList(0, 4)).containsExactly(
                List.of(sc, "qc", "veridger"),
                List.of(sc, "config", "veridger", "start=", "disabled"),
                List.of(sc, "qc", "veridger-admin"),
                List.of(sc, "config", "veridger-admin", "start=", "disabled"));
        // the two services stop side by side, each asked for its status first
        assertThat(calls.subList(4, 7)).containsExactlyInAnyOrder(
                        List.of(mcp, "status"), List.of(mcp, "stop", "/stopwait"), List.of(admin, "status"))
                .containsSubsequence(List.of(mcp, "status"), List.of(mcp, "stop", "/stopwait"));
        assertThat(calls.subList(7, 11)).containsExactly(
                List.of(sc, "qc", "veridger"),
                List.of(sc, "config", "veridger", "start=", "auto"),
                List.of(sc, "qc", "veridger-admin"),
                List.of(sc, "config", "veridger-admin", "start=", "delayed-auto"));
        assertThat(calls.subList(11, 13)).containsExactlyInAnyOrder(List.of(mcp, "start"), List.of(admin, "start"));
        assertThat(calls.getLast()).containsExactly(mcp, "status");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8835")
    @Test
    @DisplayName("the two services are stopped side by side: each stop begins while the other still runs, and a failed one "
            + "does not keep the other from being stopped")
    void theServicesStopSideBySide(@TempDir Path lib) throws Exception {
        Files.writeString(lib.resolve("veridger.exe"), "stub");
        Files.writeString(lib.resolve("veridger-admin.exe"), "stub");
        CountDownLatch stops = new CountDownLatch(2);
        SystemHostUpdateServiceControl control = new SystemHostUpdateServiceControl(spec -> {
            if ("qc".equals(spec.arguments().get(1))) {
                return new HostCommands.CommandResult(0, "        START_TYPE         : 2   AUTO_START\n", "", false);
            }
            if (!"stop".equals(spec.arguments().get(1))) {
                return new HostCommands.CommandResult(0, "Started\n", "", false);
            }
            stops.countDown();
            if (!stops.await(1, TimeUnit.MINUTES)) {
                throw new IOException("the other service was not asked to stop meanwhile");
            }
            boolean mcp = spec.arguments().getFirst().endsWith("veridger.exe");
            return new HostCommands.CommandResult(mcp ? 1 : 0, "", "", false);
        }, lib, List.of(), lib.resolve("sc.exe"));

        assertThatThrownBy(() -> control.stopServices("veridger", "veridger-admin"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("veridger stop");
        assertThat(stops.getCount()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8851")
    @Test
    @DisplayName("no step to run side by side is no failure")
    void noStepIsNoFailure() {
        assertThatCode(() -> SideBySide.run(List.of())).doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8853")
    @Test
    @DisplayName("when the operator had disabled both services, the update starts neither, and both stay disabled")
    void bothServicesThatWereDisabledStayOff(@TempDir Path lib) throws Exception {
        Files.writeString(lib.resolve("veridger.exe"), "stub");
        Files.writeString(lib.resolve("veridger-admin.exe"), "stub");
        List<List<String>> calls = Collections.synchronizedList(new ArrayList<>());
        SystemHostUpdateServiceControl control = new SystemHostUpdateServiceControl(
                winswWithDisabledServices(calls), lib, List.of(), lib.resolve("sc.exe"));

        control.stopServices("veridger", "veridger-admin");
        control.startServices("veridger", "veridger-admin");

        assertThat(calls).doesNotContain(List.of("start"));
        assertThat(calls).filteredOn(call -> "config".equals(call.getFirst()))
                .isNotEmpty().allMatch(call -> "disabled".equals(call.getLast()));
        assertThat(control.keptOff("veridger")).isTrue();
        assertThat(control.keptOff("veridger-admin")).isTrue();
    }

    /** Wrappers that record what they are called with: both services are stopped and disabled, and every call succeeds. */
    private static HostCommands winswWithDisabledServices(List<List<String>> calls) {
        return spec -> {
            calls.add(spec.arguments().subList(1, spec.arguments().size()));
            boolean type = "qc".equals(spec.arguments().get(1));
            return new HostCommands.CommandResult(0, type ? "        START_TYPE         : 4   DISABLED\n" : "Stopped\n", "", false);
        };
    }

    /** Wrappers that record their calls: the admin web is stopped, the MCP server runs, and every other call succeeds. */
    private static HostCommands winswWithAStoppedAdmin(List<List<String>> calls) {
        return spec -> {
            calls.add(spec.arguments());
            if ("qc".equals(spec.arguments().get(1))) {
                String delayed = "veridger-admin".equals(spec.arguments().getLast()) ? "  (DELAYED)" : "";
                return new HostCommands.CommandResult(0, "        START_TYPE         : 2   AUTO_START" + delayed + "\n", "",
                        false);
            }
            if ("status".equals(spec.arguments().get(1))) {
                String state = spec.arguments().getFirst().endsWith("veridger-admin.exe") ? "Stopped\n" : "Started\n";
                return new HostCommands.CommandResult(0, state, "", false);
            }
            return new HostCommands.CommandResult(0, "", "", false);
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7413")
    @Test
    @DisplayName("parses WinSW 2.x and 3.x status outputs")
    void parsesWinswStatuses() {
        assertThat(SystemHostUpdateServiceControl.parseWinswState("Started").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.ACTIVE);
        assertThat(SystemHostUpdateServiceControl.parseWinswState("Active (running)").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.ACTIVE);
        assertThat(SystemHostUpdateServiceControl.parseWinswState("Starting").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.ACTIVATING);
        assertThat(SystemHostUpdateServiceControl.parseWinswState("Restarting").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.AUTO_RESTART);
        assertThat(SystemHostUpdateServiceControl.parseWinswState("NonExistent").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.INACTIVE);
        assertThat(SystemHostUpdateServiceControl.parseWinswState("Inactive (stopped)").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.INACTIVE);
        assertThat(SystemHostUpdateServiceControl.parseWinswState("Mystery").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.UNKNOWN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7414")
    @Test
    @DisplayName("parses systemd ActiveState, SubState, and NRestarts fields")
    void parsesSystemdStatuses() {
        HostUpdateServiceControl.ServiceState active = SystemHostUpdateServiceControl.parseSystemdState(
                "ActiveState=active\nSubState=running\nNRestarts=2\n");
        assertThat(active.phase()).isEqualTo(HostUpdateServiceControl.Phase.ACTIVE);
        assertThat(active.restartCount()).isEqualTo(2L);

        assertThat(SystemHostUpdateServiceControl.parseSystemdState(
                "ActiveState=activating\nSubState=start\nNRestarts=0\n").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.ACTIVATING);
        assertThat(SystemHostUpdateServiceControl.parseSystemdState(
                "ActiveState=activating\nSubState=auto-restart\nNRestarts=1\n").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.AUTO_RESTART);
        assertThat(SystemHostUpdateServiceControl.parseSystemdState(
                "ActiveState=failed\nSubState=failed\nNRestarts=3\n").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.FAILED);
        assertThat(SystemHostUpdateServiceControl.parseSystemdState(
                "ActiveState=inactive\nSubState=dead\nNRestarts=0\n").phase())
                .isEqualTo(HostUpdateServiceControl.Phase.INACTIVE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7415")
    @Test
    @DisplayName("rejects invalid service names and reports unsupported host when neither manager exists")
    void rejectsInvalidNamesAndMissingManager(@TempDir Path lib) {
        HostCommands unused = _ -> new HostCommands.CommandResult(0, "", "", false);
        SystemHostUpdateServiceControl control = new SystemHostUpdateServiceControl(unused, lib, List.of(), null);

        assertThatThrownBy(() -> control.queryState("-evil")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> control.queryState("veridger")).isInstanceOf(UnsupportedOperationException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8100")
    @Test
    @DisplayName("the programs that control the services get no variable that puts code of the caller into them")
    void theProgramsGetNoInjectedCode(@TempDir Path root) throws Exception {
        Path lib = Files.createDirectories(root.resolve("lib"));
        Files.writeString(lib.resolve("veridger.exe"), "stub");
        List<Set<String>> stripped = new ArrayList<>();
        SystemHostUpdateServiceControl control = new SystemHostUpdateServiceControl(spec -> {
            stripped.add(spec.strippedEnvPrefixes());
            return new HostCommands.CommandResult(0, "Started", "", false);
        }, lib, List.of(), null);

        control.queryState("veridger");

        assertThat(stripped).containsExactly(HostCommands.CommandSpec.INJECTION_PREFIXES);
    }
}
