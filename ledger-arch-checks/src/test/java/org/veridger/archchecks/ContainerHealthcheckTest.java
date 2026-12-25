// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.HostShells;

/**
 * The health check of the container image, for each component that the image runs. The script runs in the shell of this host with a
 * stand-in for {@code wget} that prints the address it is asked for and ends with the exit code that the test names.
 */
@VeridgerKind("UNIT")
class ContainerHealthcheckTest {

    private static final String PROC_DIR = "PROC_DIR=\"/proc\"";

    @TempDir
    private Path work;

    /** Puts a process of the container that runs the JAR of the component into the folder that the check reads. */
    private void running(int process, String component) throws IOException {
        Path folder = Files.createDirectories(work.resolve("proc").resolve(String.valueOf(process)));
        Files.writeString(folder.resolve("cmdline"), "java\0-jar\0/opt/veridger/lib/ledger-" + component + ".jar\0");
    }

    /** What the check printed and how it ended. */
    private record Outcome(String output, int exitCode) {}

    private Outcome check(int answer, Map<String, String> environment) throws IOException, InterruptedException {
        Path shell = HostShells.findPosixShell().or(() -> HostShells.findOnPath("sh")).orElse(null);
        Assumptions.assumeTrue(shell != null, "no POSIX shell on this host");
        Path wget = Files.writeString(work.resolve("wget"),
                "#!/bin/sh\nfor last; do :; done\nprintf '%s' \"$last\"\nexit " + answer + "\n");
        assertThat(wget.toFile().setExecutable(true) || Files.isExecutable(wget)).isTrue();
        String script = Files.readString(BuildScriptRulesTest.repoRoot().resolve("deploy/docker/healthcheck.sh"));
        assertThat(script).contains(PROC_DIR);
        Files.writeString(work.resolve("healthcheck.sh"), script.replace(PROC_DIR, "PROC_DIR=\"./proc\""));
        ProcessBuilder builder = new ProcessBuilder(shell.toString(), "healthcheck.sh").directory(work.toFile())
                .redirectErrorStream(true);
        ChildEnvironment.remove(builder.environment(), "VERIDGER_COMPONENT", "SERVER_PORT");
        ChildEnvironment.put(builder.environment(), "PATH", work + File.pathSeparator + System.getenv("PATH"));
        environment.forEach((name, value) -> ChildEnvironment.put(builder.environment(), name, value));
        Process process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Outcome(output, process.waitFor());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7010")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("Without a setting the check asks the MCP server on its default port")
    void theMcpServerIsTheDefault() throws IOException, InterruptedException {
        assertThat(check(0, Map.of())).isEqualTo(new Outcome("http://127.0.0.1:8765/healthz", 0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7011")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The admin web is asked on its default port, and the check fails when it does not answer")
    void theAdminWebThatDoesNotAnswerIsUnhealthy() throws IOException, InterruptedException {
        assertThat(check(4, Map.of("VERIDGER_COMPONENT", "admin-web")))
                .isEqualTo(new Outcome("http://127.0.0.1:8865/healthz", 4));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7012")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("SERVER_PORT names the port that the check asks")
    void thePortOfTheServerIsAsked() throws IOException, InterruptedException {
        assertThat(check(0, Map.of("VERIDGER_COMPONENT", "admin-web", "SERVER_PORT", "9000")))
                .isEqualTo(new Outcome("http://127.0.0.1:9000/healthz", 0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7013")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The CLI and the server tool are healthy, and no server is asked")
    void theCliIsHealthy() throws IOException, InterruptedException {
        assertThat(check(4, Map.of("VERIDGER_COMPONENT", "cli"))).isEqualTo(new Outcome("", 0));
        assertThat(check(4, Map.of("VERIDGER_COMPONENT", "server-tool"))).isEqualTo(new Outcome("", 0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7014")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("An unknown component is unhealthy, and no server is asked")
    void anUnknownComponentIsUnhealthy() throws IOException, InterruptedException {
        assertThat(check(0, Map.of("VERIDGER_COMPONENT", "other"))).isEqualTo(new Outcome("", 1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7015")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The component that runs is checked when the argument of the entry point chose another one than the variable")
    void theRunningComponentIsChecked() throws IOException, InterruptedException {
        running(1, "admin-web");
        running(7, "server-tool");
        assertThat(check(0, Map.of("VERIDGER_COMPONENT", "mcp-server")))
                .isEqualTo(new Outcome("http://127.0.0.1:8865/healthz", 0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7016")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("The CLI is healthy also when only the argument of the entry point chose it")
    void theRunningCliIsHealthy() throws IOException, InterruptedException {
        running(1, "cli");
        assertThat(check(4, Map.of())).isEqualTo(new Outcome("", 0));
    }
}
