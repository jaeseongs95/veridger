// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.archchecks;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The script that lets npm take its packages from the mirror, run in the shell of this host with values that no server knows. */
@VeridgerKind("UNIT")
class NpmMirrorScriptTest {

    @TempDir
    private Path work;

    private WorkflowScript.Ran run(String url, String user, String password) throws IOException, InterruptedException {
        return WorkflowScript.run(work, "configure-nexus-npm-mirror.sh", Map.of("NEXUS_MIRROR_URL", url, "NEXUS_MIRROR_USER", user,
                "NEXUS_MIRROR_PASSWORD", password, "GITHUB_ACTIONS", "true", "RUNNER_TEMP", ".", "GITHUB_ENV", "env"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8296")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("the login is written into the file that npm is pointed to, for the address of the mirror alone, and the output holds it only in the line that hides it")
    void theLoginIsWrittenAndHidden() throws IOException, InterruptedException {
        WorkflowScript.Ran ran = run(" https://mirror.example.test:8443/base/ ", "ci@build", "p:/%?# w");

        assertThat(ran.exit()).as("%s", ran.output()).isZero();
        assertThat(Files.readAllLines(work.resolve("env"))).containsExactly("NPM_CONFIG_USERCONFIG=./npm-mirror.npmrc");
        String login = Base64.getEncoder().encodeToString("ci@build:p:/%?# w".getBytes(StandardCharsets.UTF_8));
        assertThat(Files.readAllLines(work.resolve("npm-mirror.npmrc"))).containsExactly(
                "registry=https://mirror.example.test:8443/base/repository/npm-group/",
                "//mirror.example.test:8443/base/repository/npm-group/:_auth=" + login);
        assertThat(ran.output()).containsExactly("::add-mask::mirror.example.test:8443", "::add-mask::mirror.example.test",
                "::add-mask::" + login, "Configured the Nexus mirror as the registry of npm.");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8297")
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    @DisplayName("without one of the secrets, as in a fork, npm keeps its own registry and nothing is written")
    void aForkKeepsTheRegistryOfNpm() throws IOException, InterruptedException {
        for (List<String> secrets : List.of(List.of("", "", ""), List.of("https://mirror.example.test", "ci", ""))) {
            WorkflowScript.Ran ran = run(secrets.getFirst(), secrets.get(1), secrets.getLast());
            assertThat(ran.exit()).as("%s", ran.output()).isZero();
            assertThat(work).isEmptyDirectory();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8298")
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
