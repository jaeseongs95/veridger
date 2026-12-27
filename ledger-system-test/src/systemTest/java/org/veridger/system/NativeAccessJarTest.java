// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarFile;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Every executable jar of the product reaches a native boundary class of the operating system and allows native access in its
 * manifest, so that the JVM prints no warning. The boundary classes are:
 * <ul>
 * <li>{@code WindowsAccountNames} for the accounts of Windows;</li>
 * <li>{@code WindowsPinnedDirectory} for a folder that is held while files are written into it (also when the resident hook jar
 * installs the hook);</li>
 * <li>{@code WindowsProcessExit} for the wait until an ended command of the hook installation has closed its files;</li>
 * <li>{@code WindowsIsolatedProcess} for the start of the resident program by the light hook client.</li>
 * </ul>
 * On a Windows host the packaged command line tool really makes the call: it asks for the service account to protect the secret
 * it stores. Nothing is added to its standard output or standard error.
 */
@VeridgerKind("E2E")
class NativeAccessJarTest {

    private static final int PROCESS_SECONDS = 120;
    private static final String ATTRIBUTE = "Enable-Native-Access";

    private static Path jar(String property) {
        String value = System.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("the test property " + property + " is not set (ledger-system-test/build.gradle.kts passes it)");
        }
        return Path.of(value);
    }

    private static @Nullable String attribute(Path jar) throws IOException {
        try (JarFile file = new JarFile(jar.toFile())) {
            return file.getManifest().getMainAttributes().getValue(ATTRIBUTE);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0008")
    @Test
    @DisplayName("the jars of the command line tool, the server tool, the MCP server, the admin web, the light hook client and the resident hook program carry Enable-Native-Access: ALL-UNNAMED")
    void theManifestsAllowNativeAccessWhereTheCallIs() throws IOException {
        for (String property : new String[] {
                "ledger.cli.jar", "ledger.server-tool.jar", "ledger.mcp.jar", "ledger.admin.jar", "ledger.hook.jar" }) {
            assertThat(attribute(jar(property))).as(property).isEqualTo("ALL-UNNAMED");
        }
        Path residentJar = jar("ledger.hook.jar").resolveSibling("ledger-hook-resident.jar");
        assertThat(attribute(residentJar)).as("the resident program of the hook").isEqualTo("ALL-UNNAMED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0009")
    @Test
    @DisplayName("the packaged command line tool stores a secret with nothing on its standard error and nothing but its own message on its standard output (on Windows it asks the operating system for the service account to protect the secret)")
    void theToolPrintsNoWarning(@TempDir Path work) throws IOException {
        Path home = Files.createDirectory(work.resolve("home"));
        String secret = "native-access-probe-0123456789";

        JavaProcess.Result result = JavaProcess.run(work, java.util.Map.of(), secret + "\n", PROCESS_SECONDS, jar("ledger.cli.jar"),
                "secret-set", "ledger.jdbc.password", "--stdin", "--ledger.secrets.home=" + home);

        assertThat(result.exit()).as(result.streams()).isZero();
        assertThat(result.err()).as("no warning of the JVM about a restricted method").doesNotContain("WARNING").doesNotContain("restricted")
                .isEmpty();
        assertThat(result.out()).doesNotContain(secret).doesNotContain("WARNING");
        assertThat(home.resolve("secrets/common/ledger.jdbc.password")).isRegularFile();
    }
}
