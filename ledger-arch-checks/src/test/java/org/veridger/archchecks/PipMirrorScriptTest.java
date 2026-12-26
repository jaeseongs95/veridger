// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

/** The script that lets pip take its packages from the mirror, run in the shell of this host with values that no server knows. */
@VeridgerKind("UNIT")
class PipMirrorScriptTest {

    private static final Path SCRIPT = BuildScriptRulesTest.repoRoot().resolve(".github/scripts/configure-nexus-pip-mirror.sh");

    @TempDir
    private Path work;

    private record Ran(int exit, List<String> output) {
    }

    private Ran run(String url, String user, String password) throws IOException, InterruptedException {
        Path shell = HostShells.findPosixShell().or(() -> HostShells.findOnPath("sh")).orElse(null);
        Assumptions.assumeTrue(shell != null, "no POSIX shell on this host");
        ProcessBuilder builder = new ProcessBuilder(shell.toString(), SCRIPT.toString()).directory(work.toFile())
                .redirectErrorStream(true);
        ChildEnvironment.put(builder.environment(), "NEXUS_MIRROR_URL", url);
        ChildEnvironment.put(builder.environment(), "NEXUS_MIRROR_USER", user);
        ChildEnvironment.put(builder.environment(), "NEXUS_MIRROR_PASSWORD", password);
        ChildEnvironment.put(builder.environment(), "RUNNER_TEMP", ".");
        ChildEnvironment.put(builder.environment(), "GITHUB_ENV", "env");
        Process process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Ran(process.waitFor(), output.lines().toList());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7995")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the login is written encoded into the file that pip is pointed to, and the output holds it, encoded and with the host, only in the lines that hide it")
    void theLoginIsEncodedAndHidden() throws IOException, InterruptedException {
        Ran ran = run(" https://mirror.example.test:8443/base/ ", "ci@build", "p:/%?# w");

        assertThat(ran.exit()).as("%s", ran.output()).isZero();
        assertThat(Files.readAllLines(work.resolve("env"))).containsExactly("PIP_CONFIG_FILE=./pip-mirror.conf");
        assertThat(Files.readAllLines(work.resolve("pip-mirror.conf"))).containsExactly("[global]",
                "index-url = https://ci%40build:p%3A%2F%25%3F%23%20w@mirror.example.test:8443/base/repository/pypi-proxy/simple");
        // the runner reads %25 as %
        assertThat(ran.output()).containsExactly("::add-mask::mirror.example.test:8443", "::add-mask::mirror.example.test",
                "::add-mask::ci%2540build", "::add-mask::p%253A%252F%2525%253F%2523%2520w",
                "Configured the Nexus mirror as the index of pip.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7996")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("without one of the secrets, as in a fork, pip keeps its own index and nothing is written")
    void aForkKeepsTheIndexOfPip() throws IOException, InterruptedException {
        for (List<String> secrets : List.of(List.of("", "", ""), List.of("https://mirror.example.test", "ci", ""))) {
            Ran ran = run(secrets.getFirst(), secrets.get(1), secrets.getLast());
            assertThat(ran.exit()).as("%s", ran.output()).isZero();
            assertThat(work).isEmptyDirectory();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7997")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("an address that is not https stops the job before the login is written, and is not printed")
    void aLoginGoesOverHttpsAlone() throws IOException, InterruptedException {
        Ran ran = run("http://mirror.example.test", "ci", "secret-of-a-test");

        assertThat(ran.exit()).isEqualTo(1);
        assertThat(ran.output()).containsExactly("The address of the Nexus mirror is no https address.");
        assertThat(work).isEmptyDirectory();
    }
}
