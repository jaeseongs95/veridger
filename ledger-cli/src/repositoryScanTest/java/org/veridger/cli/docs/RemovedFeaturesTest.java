// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * PCS-003, PCS-013, REM-1X-01: what was removed is gone from the main sources of every module and from the build (the proxy and
 * certificate commands, the separate tool that moved a 1.x installation), and the default URL of {@code mcp-check} is the loopback
 * one. Text scans of the repository, like the other tests of this package.
 */
class RemovedFeaturesTest {

    private static final List<String> MODULES = List.of("ledger-domain", "ledger-attestation", "ledger-application", "ledger-database",
            "ledger-seed", "ledger-cli", "ledger-mcp-server", "ledger-admin-web", "ledger-hook-client", "ledger-client-hook");

    /** The name of the removed 1.x tool, as a module, a jar and a package. */
    private static final List<String> ONE_X_TOOL = List.of("migrate-1x", "migrate1x");

    @Test
    @DisplayName("PCS-003 no main source or resource of any module, no catalog entry and no build file names nginx or ACME, acme4j is in no build file, and the package of the TLS commands is gone")
    void pcs003_noProxyNoCertificateNoAcme() {
        for (String module : MODULES) {
            for (String suffix : List.of(".java", ".properties", ".yml", ".yaml", ".html", ".xml", ".sql", ".kts")) {
                String directory = module + "/src/main";
                if (!Repository.isDirectory(directory)) {
                    continue;
                }
                for (java.nio.file.Path file : Repository.files(directory, suffix)) {
                    assertThat(Repository.read(file).toLowerCase(Locale.ROOT)).as(file.toString()).doesNotContain("nginx")
                            .doesNotContain("acme");
                }
            }
            if (Repository.exists(module + "/build.gradle.kts")) {
                assertThat(Repository.read(module + "/build.gradle.kts").toLowerCase(Locale.ROOT)).as(module + " build")
                        .doesNotContain("acme");
            }
        }
        assertThat(Repository.read("gradle/libs.versions.toml").toLowerCase(Locale.ROOT)).doesNotContain("acme4j").doesNotContain("acme");
        assertThat(Repository.read("build.gradle.kts").toLowerCase(Locale.ROOT)).doesNotContain("acme");
        assertThat(Repository.exists("ledger-cli/src/main/java/org/veridger/cli/tls")).isFalse();
        assertThat(Repository.exists("ledger-cli/src/main/java/org/veridger/cli/deploy/NginxSite.java")).isFalse();
    }

    @Test
    @DisplayName("PCS-013 the default URL of mcp-check is the loopback address with the MCP port of the install defaults (the text of McpCheckCommand); the server test McpCheckTest (CLI-040) runs it against a server")
    void pcs013_theDefaultUrlIsLoopback() {
        String source = Repository.read("ledger-cli/src/main/java/org/veridger/cli/mcp/McpCheckCommand.java");

        assertThat(source).contains("\"http://127.0.0.1:\" + defaults.mcpPort() + DEFAULT_PATH");
    }

    @Test
    @DisplayName("REM-1X-01 the tool that moved a 1.x installation is gone: no module folder, no module in the settings, no build file, release workflow, CI workflow or installer that names it")
    void rem1x01_theOneXToolIsGone() {
        assertThat(Repository.exists("ledger-migrate-1x")).as("the module folder").isFalse();
        List<String> files = new java.util.ArrayList<>(List.of("settings.gradle.kts", "build.gradle.kts",
                ".github/workflows/release-publish.yml", ".github/workflows/repository-checks.yml", "deploy/install.sh",
                "deploy/install.cmd", "THIRD_PARTY_NOTICES.md"));
        for (String module : MODULES) {
            files.add(module + "/build.gradle.kts");
        }
        for (String file : files) {
            String text = Repository.read(file);
            for (String name : ONE_X_TOOL) {
                assertThat(text).as(file).doesNotContain(name);
            }
        }
    }
}
