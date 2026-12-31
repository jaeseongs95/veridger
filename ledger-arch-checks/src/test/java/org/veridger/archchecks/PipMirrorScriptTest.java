// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The script that lets pip take its packages from the mirror, run in the shell of this host with values that no server knows. */
@VeridgerKind("UNIT")
class PipMirrorScriptTest {

    @TempDir
    private Path work;

    private WorkflowScript.Ran run(String url, String user, String password) throws IOException, InterruptedException {
        return WorkflowScript.run(work, "configure-nexus-pip-mirror.sh", Map.of("NEXUS_MIRROR_URL", url, "NEXUS_MIRROR_USER", user,
                "NEXUS_MIRROR_PASSWORD", password, "RUNNER_TEMP", ".", "GITHUB_ENV", "env"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7995")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the login is written encoded into the file that pip is pointed to, and the output holds it, encoded and with the host, only in the lines that hide it")
    void theLoginIsEncodedAndHidden() throws IOException, InterruptedException {
        WorkflowScript.Ran ran = run(" https://mirror.example.test:8443/base/ ", "ci@build", "p:/%?# w");

        assertThat(ran.exit()).as("%s", ran.output()).isZero();
        assertThat(Files.readAllLines(work.resolve("env"))).containsExactly("PIP_CONFIG_FILE=./pip-mirror.conf");
        assertThat(Files.readAllLines(work.resolve("pip-mirror.conf"))).containsExactly("[global]",
                "index-url = https://ci%40build:p%3A%2F%25%3F%23%20w@mirror.example.test:8443/base/repository/pypi-group/simple");
        // the runner reads %25 as %
        assertThat(ran.output()).containsExactly("::add-mask::mirror.example.test:8443", "::add-mask::mirror.example.test",
                "::add-mask::ci%2540build", "::add-mask::p%253A%252F%2525%253F%2523%2520w",
                "Configured the Nexus mirror as the index of pip.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7996")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("without one of the secrets, as in a fork, pip keeps its own index and nothing is written, and a build that is published stops")
    void aForkKeepsTheIndexOfPip() throws IOException, InterruptedException {
        for (List<String> secrets : List.of(List.of("", "", ""), List.of("https://mirror.example.test", "ci", ""))) {
            WorkflowScript.Ran ran = run(secrets.getFirst(), secrets.get(1), secrets.getLast());
            assertThat(ran.exit()).as("%s", ran.output()).isZero();
            assertThat(work).isEmptyDirectory();
        }
        WorkflowScript.Ran published = WorkflowScript.run(work, "configure-nexus-pip-mirror.sh", Map.of("NEXUS_MIRROR_REQUIRED", "true",
                "NEXUS_MIRROR_URL", "", "NEXUS_MIRROR_USER", "", "NEXUS_MIRROR_PASSWORD", ""));
        assertThat(published.exit()).isEqualTo(1);
        assertThat(work).isEmptyDirectory();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7997")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("an address that is not https stops the job before the login is written, and is not printed")
    void aLoginGoesOverHttpsAlone() throws IOException, InterruptedException {
        WorkflowScript.Ran ran = run("http://mirror.example.test", "ci", "secret-of-a-test");

        assertThat(ran.exit()).isEqualTo(1);
        assertThat(ran.output()).containsExactly("The address of the Nexus mirror is no https address.");
        assertThat(work).isEmptyDirectory();
    }
}
