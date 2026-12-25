// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * What the installers read from the packaged {@code ledger-cli.jar}: the answer of {@code install-default} is the standard output
 * of its process, so nothing else may be there, whatever the logging of the packaged tool does.
 */
@VeridgerKind("E2E")
class InstallDefaultSystemTest {

    private static final int PROCESS_SECONDS = 180;

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0035")
    @Test
    @DisplayName("install-default answers one line on the standard output and nothing on the standard error; a refused name gives exit 2, nothing on the standard output, and the report on the standard error")
    void installDefaultKeepsTheLogOffTheStandardOutput(@TempDir Path work) throws IOException {
        Path cliJar = Path.of(System.getProperty("ledger.cli.jar"));
        JavaProcess.Result answer = JavaProcess.run(work, Map.of(), null, PROCESS_SECONDS, cliJar,
                "--ledger.secrets.home=" + InstalledInstance.slash(work.resolve("nonexistent")), "install-default",
                "instance-name");
        assertThat(answer.exit()).as(answer.streams()).isZero();
        assertThat(answer.out().lines().toList()).as(answer.streams()).hasSize(1);
        assertThat(answer.err()).as(answer.streams()).isEmpty();

        JavaProcess.Result refused = JavaProcess.run(work, Map.of(), null, PROCESS_SECONDS, cliJar,
                "--ledger.secrets.home=" + InstalledInstance.slash(work.resolve("nonexistent")), "install-default",
                "no-such-name");
        assertThat(refused.exit()).as(refused.streams()).isEqualTo(2);
        assertThat(refused.out()).as(refused.streams()).isEmpty();
        assertThat(refused.err()).as(refused.streams()).isNotBlank();
    }
}
