// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.InstalledCli.Run;

/** A start of the built jar that a settings file of the host stops: what is shown of it. */
@VeridgerKind("CLI")
class BrokenSettingsFileTest {

    private static final Path SERVER_TOOL = Path.of(System.getProperty("ledger.test.server-tool-jar"));

    @TempDir
    private Path directory;

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWF01")
    @ParameterizedTest
    @ValueSource(strings = { "application.yaml", "local.yaml", "jdbc-driver.yaml", "driver-state/jdbc-driver.yaml" })
    @DisplayName("a settings file of the host that is no YAML stops a command with exit code 1 and one line on the standard error that names the file and the line and shows none of its text; the standard output stays empty")
    void theLineOfTheFileIsNeverShown(String name) throws IOException, InterruptedException {
        InstalledCli host = InstalledCli.in(directory);
        Path settings = host.home().resolve("no-installation").resolve(name);
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, "ledger:\n  jdbc:\n    password: *Sup3rSecretValue\n");

        Run run = host.run(SERVER_TOOL, Map.of(), "install-default", "instance-name");

        assertThat(run.exit()).as(run.toString()).isEqualTo(1);
        assertThat(run.out()).isEmpty();
        assertThat(run.err()).singleElement().asString().contains(settings.getFileName().toString(), "3번째 줄")
                .doesNotContain("Sup3rSecretValue");
    }
}
