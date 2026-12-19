// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * UPD-WAIT-01: the host updater ({@code deploy/veridger-updater.sh}) waited a fixed 30 seconds for {@code /healthz} after it restarted
 * the services, and rolled back a correct update because the MCP server needed 31 seconds to start. It now waits as long as
 * systemd says the unit is starting or running and gives up at once when the unit is not.
 *
 * <p>The code under test is the real wait of the script (the lines between its two marker comments), run by a POSIX shell with
 * {@code systemctl}, {@code curl} and {@code sleep} replaced by shell functions that follow a scenario by the number of the
 * call. Nothing sleeps: a start of 45 seconds is 45 calls of the fake {@code curl}, and the test takes a fraction of a second.
 * No wall-clock limit is asserted anywhere.
 */
class HostUpdaterHealthWaitTest {

    private static final String UPDATER = "deploy/veridger-updater.sh";
    private static final String BEGIN = "# --- begin service start wait";
    private static final String END = "# --- end service start wait";

    /** The wait of the updater as it was before the change: 30 tries, one second apart, no look at the unit. */
    private static final String LEGACY = """
            check_health() {
              port=$1
              i=0
              while [ "$i" -lt 30 ]; do
                body=$(curl --noproxy '*' -fsS --max-time 2 "http://127.0.0.1:$port/healthz" 2>/dev/null || true)
                case $body in
                  *'"status":"UP"'*) return 0 ;;
                esac
                i=$((i + 1))
                sleep 1
              done
              return 1
            }
            check_health "$PORT" && HEALTH_RESULT=0 || HEALTH_RESULT=1
            HEALTH_FAILURE="legacy"
            """;

    private static final String CURRENT = """
            wait_for_health "$UNIT" "$PORT" MCP && HEALTH_RESULT=0 || HEALTH_RESULT=1
            """;

    @BeforeAll
    static void needsShell() throws Exception {
        Process probe;
        try {
            probe = new ProcessBuilder("sh", "-c", "exit 0").start();
        } catch (IOException noShell) {
            org.junit.jupiter.api.Assumptions.abort("needs a POSIX sh");
            return;
        }
        assertThat(probe.waitFor(20, TimeUnit.SECONDS)).isTrue();
    }

    /** What one run of the harness reported. */
    private record Outcome(int result, int curls, int sleeps, String failure) {
    }

    @Test
    @DisplayName("UPD-WAIT-01 a start that needs 45 seconds is waited for: the updater no longer gives up after 30 tries")
    void aLateStartIsWaitedFor(@TempDir Path tmp) throws Exception {
        Map<String, String> scenario = Map.of("UP_AT", "46");

        Outcome current = run(tmp.resolve("current"), CURRENT, scenario);
        assertThat(current.result()).as(current.failure()).isZero();
        assertThat(current.curls()).as("the answer of /healthz was asked 46 times, once a (simulated) second").isEqualTo(46);
        assertThat(current.sleeps()).isEqualTo(45);

        Outcome legacy = run(tmp.resolve("legacy"), LEGACY, scenario);
        assertThat(legacy.result()).as("the wait of before the change rolled this update back").isEqualTo(1);
        assertThat(legacy.curls()).isEqualTo(30);
    }

    @Test
    @DisplayName("UPD-WAIT-01 a start under way (activating) is waited for as well as a running one")
    void anActivatingUnitIsWaitedFor(@TempDir Path tmp) throws Exception {
        Outcome outcome = run(tmp, CURRENT, Map.of("UP_AT", "40", "ACTIVATING_UNTIL", "35"));
        assertThat(outcome.result()).as(outcome.failure()).isZero();
        assertThat(outcome.curls()).isEqualTo(40);
    }

    @Test
    @DisplayName("UPD-WAIT-01 a service that is up at the first look is accepted without waiting")
    void anAnsweringServiceIsNotHeldBack(@TempDir Path tmp) throws Exception {
        Outcome outcome = run(tmp, CURRENT, Map.of("UP_AT", "1"));
        assertThat(outcome.result()).isZero();
        assertThat(outcome.sleeps()).isZero();
    }

    @Test
    @DisplayName("UPD-WAIT-01 a unit that failed is given up on at once, with the state of the unit as the reason, not after the ceiling")
    void aFailedUnitIsGivenUpOnAtOnce(@TempDir Path tmp) throws Exception {
        Outcome outcome = run(tmp, CURRENT, Map.of("UP_AT", "100000", "FAILED_AT", "4"));
        assertThat(outcome.result()).isEqualTo(1);
        assertThat(outcome.curls()).as("the look at the unit after the 4th answer that did not come ended the wait").isEqualTo(4);
        assertThat(outcome.sleeps()).isEqualTo(3);
        assertThat(outcome.failure()).contains("MCP service veridger is failed (failed)").contains("did not return UP")
                .doesNotContain("ceiling");
    }

    @Test
    @DisplayName("UPD-WAIT-01 a unit that stopped (inactive) is given up on at once")
    void aStoppedUnitIsGivenUpOnAtOnce(@TempDir Path tmp) throws Exception {
        Outcome outcome = run(tmp, CURRENT, Map.of("UP_AT", "100000", "INACTIVE_AT", "2"));
        assertThat(outcome.result()).isEqualTo(1);
        assertThat(outcome.curls()).isEqualTo(2);
        assertThat(outcome.failure()).contains("is inactive (dead)");
    }

    @Test
    @DisplayName("UPD-WAIT-01 a unit that crashed and waits for its restart (auto-restart) is given up on at once")
    void aCrashedUnitIsGivenUpOnAtOnce(@TempDir Path tmp) throws Exception {
        Outcome outcome = run(tmp, CURRENT, Map.of("UP_AT", "100000", "AUTO_RESTART_AT", "3"));
        assertThat(outcome.result()).isEqualTo(1);
        assertThat(outcome.curls()).isEqualTo(3);
        assertThat(outcome.failure()).contains("crashed and waits for its restart (auto-restart)");
    }

    @Test
    @DisplayName("UPD-WAIT-01 a unit that systemd restarted (NRestarts grew) is given up on at once")
    void aRestartedUnitIsGivenUpOnAtOnce(@TempDir Path tmp) throws Exception {
        Outcome outcome = run(tmp, CURRENT, Map.of("UP_AT", "100000", "RESTARTS_GREW_AT", "5"));
        assertThat(outcome.result()).isEqualTo(1);
        assertThat(outcome.curls()).isEqualTo(5);
        assertThat(outcome.failure()).contains("was restarted by systemd after a crash (0 to 1 restarts)");
    }

    @Test
    @DisplayName("UPD-WAIT-01 a service that runs but never answers is given up on at the safety ceiling, and the reason says so")
    void aSilentServiceIsGivenUpOnAtTheCeiling(@TempDir Path tmp) throws Exception {
        Outcome outcome = run(tmp, CURRENT, Map.of("UP_AT", "100000", "CEILING", "12"));
        assertThat(outcome.result()).isEqualTo(1);
        assertThat(outcome.curls()).as("one answer asked per simulated second, the ceiling after twelve of them").isEqualTo(13);
        assertThat(outcome.sleeps()).isEqualTo(12);
        assertThat(outcome.failure()).contains("is still running but /healthz did not return UP within the 12s safety ceiling");
    }

    @Test
    @DisplayName("UPD-WAIT-01 the updater waits for MCP and then Admin, rolls back with the reason of the wait, and the ceiling is a number below the unit timeout")
    void theUpdaterUsesTheWaitAndKeepsTheCeilingBelowTheUnitTimeout() {
        String script = Repository.read(UPDATER);
        assertThat(script).contains("wait_for_health \"$SVC\" \"$MCP_PORT\" MCP || rollback \"$HEALTH_FAILURE\"",
                "wait_for_health \"$ADMIN\" \"$ADMIN_PORT\" Admin || rollback \"$HEALTH_FAILURE\"");
        assertThat(script.indexOf("wait_for_health \"$SVC\"")).isLessThan(script.indexOf("wait_for_health \"$ADMIN\""));
        assertThat(script).as("no fixed 30 second wait is left").doesNotContain("within 30s", "-lt 30");

        java.util.regex.Matcher ceiling = java.util.regex.Pattern.compile("(?m)^HEALTH_CEILING=(\\d+)$").matcher(script);
        assertThat(ceiling.find()).isTrue();
        int seconds = Integer.parseInt(ceiling.group(1));
        String installer = Repository.read("deploy/install.sh");
        assertThat(installer).contains("TimeoutStartSec=30min");
        assertThat(2 * seconds).as("the two waits stay below the 30 minutes of the updater unit").isLessThan(30 * 60);
        assertThat(seconds).as("far above the longest measured start (about 40 s)").isGreaterThanOrEqualTo(300);
    }

    @Test
    @DisplayName("UPD-WAIT-01 --health-ceiling takes a number of seconds and nothing else (refused before anything is touched)")
    void theCeilingOptionIsValidated() throws Exception {
        Path script = Repository.resolve(UPDATER);
        Process process = new ProcessBuilder("sh", slash(script), "--health-ceiling=soon").redirectErrorStream(true).start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).as(out).isTrue();
        assertThat(process.exitValue()).as(out).isEqualTo(1);
        assertThat(out).contains("invalid health-ceiling");
    }

    private static Outcome run(Path state, String call, Map<String, String> scenario) throws Exception {
        Files.createDirectories(state);
        String script = Repository.read(UPDATER);
        int begin = script.indexOf(BEGIN);
        int end = script.indexOf(END);
        assertThat(begin).as("the begin marker of the wait").isGreaterThanOrEqualTo(0);
        assertThat(end).as("the end marker of the wait").isGreaterThan(begin);
        String block = script.substring(script.indexOf('\n', begin) + 1, end);
        Files.writeString(state.resolve("wait.sh"), block, StandardCharsets.UTF_8);

        Map<String, String> values = new LinkedHashMap<>();
        values.put("UP_AT", "1");
        values.put("ACTIVATING_UNTIL", "0");
        values.put("FAILED_AT", "0");
        values.put("INACTIVE_AT", "0");
        values.put("AUTO_RESTART_AT", "0");
        values.put("RESTARTS_GREW_AT", "0");
        values.put("CEILING", "600");
        values.putAll(scenario);
        String settings = values.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).collect(Collectors.joining("\n"));

        String harness = """
                set -u
                %s
                STATE=%s
                UNIT=veridger
                PORT=8765
                HEALTH_CEILING=$CEILING
                HEALTH_FAILURE=
                HEALTH_RESULT=
                bump() { printf 'x\\n' >> "$STATE/$1"; }
                count() { if [ -f "$STATE/$1" ]; then wc -l < "$STATE/$1" | tr -d ' '; else echo 0; fi; }
                sleep() { bump sleeps; }
                curl() {
                  bump curls
                  if [ "$(count curls)" -ge "$UP_AT" ]; then printf '{"status":"UP"}'; else return 7; fi
                }
                at_least() { [ "$1" -gt 0 ] && [ "$(count curls)" -ge "$1" ]; }
                systemctl() {
                  # systemctl show -p <property> <unit>
                  case $3 in
                    ActiveState)
                      if at_least "$FAILED_AT"; then echo ActiveState=failed
                      elif at_least "$INACTIVE_AT"; then echo ActiveState=inactive
                      elif at_least "$AUTO_RESTART_AT"; then echo ActiveState=activating
                      elif [ "$(count curls)" -lt "$ACTIVATING_UNTIL" ]; then echo ActiveState=activating
                      else echo ActiveState=active; fi ;;
                    SubState)
                      if at_least "$FAILED_AT"; then echo SubState=failed
                      elif at_least "$INACTIVE_AT"; then echo SubState=dead
                      elif at_least "$AUTO_RESTART_AT"; then echo SubState=auto-restart
                      else echo SubState=running; fi ;;
                    NRestarts)
                      if at_least "$RESTARTS_GREW_AT"; then echo NRestarts=1; else echo NRestarts=0; fi ;;
                  esac
                }
                . "$STATE/wait.sh"
                %s
                printf 'RESULT=%%s\\nCURLS=%%s\\nSLEEPS=%%s\\nFAILURE=%%s\\n' "$HEALTH_RESULT" "$(count curls)" "$(count sleeps)" "$HEALTH_FAILURE"
                """.formatted(settings, slash(state), call);
        Path file = state.resolve("harness.sh");
        Files.writeString(file, harness, StandardCharsets.UTF_8);

        Process process = new ProcessBuilder("sh", slash(file)).redirectErrorStream(true).start();
        String out;
        try (BufferedReader processReader = process.inputReader(StandardCharsets.UTF_8)) {
            out = processReader.lines().collect(Collectors.joining("\n"));
        }
        assertThat(process.waitFor(120, TimeUnit.SECONDS)).as(out).isTrue();
        assertThat(process.exitValue()).as(out).isZero();
        Map<String, String> report = out.lines().filter(line -> line.contains("="))
                .collect(Collectors.toMap(line -> line.substring(0, line.indexOf('=')),
                        line -> line.substring(line.indexOf('=') + 1), (first, second) -> first));
        return new Outcome(Integer.parseInt(report.get("RESULT")), Integer.parseInt(report.get("CURLS")),
                Integer.parseInt(report.get("SLEEPS")), report.getOrDefault("FAILURE", ""));
    }

    private static String slash(Path path) {
        return path.toAbsolutePath().toString().replace('\\', '/');
    }
}
