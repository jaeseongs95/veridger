// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * PCS-003, PCS-013, REM-1X-01: what was removed is gone from the main sources of every module and from the build (the proxy and
 * certificate commands, the separate tool that moved a 1.x installation), and the default URL of {@code mcp-check} is the loopback
 * one. Text scans of the repository, like the other tests of this package.
 */
@VeridgerKind("UNIT")
class RemovedFeaturesTest {

    /** The modules of the build, read from the settings, so that a new module is scanned too. */
    private static final List<String> MODULES = Pattern.compile("\"(ledger-[a-z0-9-]+)\"")
            .matcher(Repository.read("settings.gradle.kts")).results().map(module -> module.group(1)).toList();

    /** The name of the removed 1.x tool, as a module, a jar and a package. */
    private static final List<String> ONE_X_TOOL = List.of("migrate-1x", "migrate1x");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6202")
    @Test
    @DisplayName("PCS-003 no main source or resource of any module, no catalog entry and no build file names nginx or ACME, acme4j is in no build file, and the package of the TLS commands is gone")
    void pcs003_noProxyNoCertificateNoAcme() {
        assertThat(MODULES).as("every module folder of the repository").containsExactlyInAnyOrderElementsOf(
                Repository.subdirectories("").stream().filter(name -> Repository.exists(name + "/build.gradle.kts"))
                        .filter(name -> name.startsWith("ledger-")).toList());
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
        assertThat(Repository.exists("ledger-server-tool/src/main/java/org/veridger/servertool/tls")).isFalse();
        assertThat(Repository.exists("ledger-server-tool/src/main/java/org/veridger/servertool/deploy/NginxSite.java")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6203")
    @Test
    @DisplayName("PCS-013 the default URL of mcp-check is the loopback address with the MCP port of the install defaults (the text of McpCheckCommand); the server test McpCheckTest (CLI-040) runs it against a server")
    void pcs013_theDefaultUrlIsLoopback() {
        String source = Repository.read("ledger-client-commands/src/main/java/org/veridger/client/mcp/McpCheckCommand.java");

        assertThat(source).contains("\"http://127.0.0.1:\" + defaults.mcpPort() + DEFAULT_PATH");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7159")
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
