// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.cli.CliCommand;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.ExitStatus;
import org.veridger.migrate1x.database.LegacySourceProperties;
import org.veridger.migrate1x.support.EnglishMessages;
import org.veridger.migrate1x.support.RecordingOutput;
import org.veridger.migrate1x.support.ToolExtension;
import org.veridger.migrate1x.support.ToolExtension.Outcome;
import org.veridger.migrate1x.support.ToolExtension.Tool;
import org.veridger.migrate1x.tool.ToolCommand;

/**
 * M1X-020 (the command line of the tool: no command, an unknown command, {@code --help}, the order of the usage lines and the line of
 * the refused command only), CLI-013 (the command {@code import-1x}, its flag and its settings, now of the tool) and CLI-PRN-14 (the
 * names {@code import-secrets-1x} of the tool and {@code token-generate --copy-to} of {@code ledger-cli}). No database and no driver.
 */
@ExtendWith({ OutputCaptureExtension.class, ToolExtension.class, EnglishMessages.class })
class ToolCommandLineTest {

    private static final List<String> ORDER = List.of("stop-1x", "import-secrets-1x", "import-1x", "retire-1x");

    @TempDir
    Path tmp;

    /** The commands whose usage line is in the report, in the order of the report, each once. */
    private static List<String> usageLines(String report) {
        List<String> found = new java.util.ArrayList<>();
        for (String line : report.lines().toList()) {
            for (ToolCommand command : ToolCommand.values()) {
                if (line.strip().startsWith(command.cliName() + " ")) {
                    found.add(command.cliName());
                }
            }
        }
        return List.copyOf(new LinkedHashSet<>(found));
    }

    private Outcome run(Tool tool, String... args) {
        return tool.run(tmp.resolve("secrets"), null, new RecordingOutput(), args);
    }

    @Test
    @DisplayName("M1X-020: the jar with no command is MISSING_COMMAND (exit 2) and shows the usage lines of the four commands in the order stop-1x, import-secrets-1x, import-1x, retire-1x")
    void m1x020_noCommand(Tool tool, CapturedOutput captured) {
        Outcome result = run(tool);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(ErrorCode.MISSING_COMMAND);
        assertThat(captured.getAll()).contains("Usage: java -jar ledger-migrate-1x.jar").contains("No command was given.");
        assertThat(usageLines(captured.getAll())).containsExactlyElementsOf(ORDER);
    }

    @Test
    @DisplayName("M1X-020: an unknown command, a word that is no command (help, when it reaches the application; the main method answers it before, CLH-07) is UNKNOWN_COMMAND (exit 2) with the usage lines of the four commands in the same order")
    void m1x020_unknownCommand(Tool tool, CapturedOutput captured) {
        Outcome result = run(tool, "help");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(ErrorCode.UNKNOWN_COMMAND);
        assertThat(captured.getAll()).contains("Unknown command.");
        assertThat(usageLines(captured.getAll())).containsExactlyElementsOf(ORDER);
    }

    @Test
    @DisplayName("M1X-020: --help that reaches the application (the main method answers it before, CLH-07) is no command and no option of the tool: exit 2 and the usage lines of the four commands in the same order")
    void m1x020_helpOption(Tool tool, CapturedOutput captured) {
        Outcome result = run(tool, "--help");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(ErrorCode.MISSING_COMMAND);
        assertThat(usageLines(captured.getAll())).containsExactlyElementsOf(ORDER);
    }

    @ParameterizedTest
    @EnumSource(ToolCommand.class)
    @DisplayName("M1X-020: a refused option of a command shows that command's usage line only (exit 2, UNKNOWN_OPTION)")
    void m1x020_aRefusedOptionShowsOneLine(ToolCommand command, Tool tool, CapturedOutput captured) {
        Outcome result = run(tool, command.cliName(), "--no-such-option");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(ErrorCode.UNKNOWN_OPTION);
        assertThat(captured.getAll()).contains("Usage: java -jar ledger-migrate-1x.jar");
        assertThat(usageLines(captured.getAll())).containsExactly(command.cliName());
    }

    private static Properties bundle() throws IOException {
        Properties properties = new Properties();
        try (InputStream stream = ToolCommandLineTest.class.getResourceAsStream("/messages/migrate-1x.properties")) {
            assertThat(stream).isNotNull();
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @Test
    @DisplayName("CLI-013: import-1x is a command of ledger-migrate-1x and no command of ledger-cli; its usage line has the flag --verify-only and names the settings ledger.import.source.url, .username and .schema; the settings bind as url, username, password and schema (default ledger) of ledger.import.source, and the password is never printed")
    void cli013_importIsTheCommandOfTheTool() throws IOException {
        assertThat(ToolCommand.parse("import-1x")).contains(ToolCommand.IMPORT_1X);
        assertThat(CliCommand.parse("import-1x")).isEmpty();
        String usage = bundle().getProperty(ToolCommand.IMPORT_1X.usageKey());
        assertThat(usage).startsWith("import-1x [--verify-only]").contains("ledger.import.source.url", "ledger.import.source.username",
                "ledger.import.source.schema");

        String password = "Src-Pw-unique-0d1c2b";
        LegacySourceProperties bound = new Binder(new MapConfigurationPropertySource(Map.of("ledger.import.source.url",
                "jdbc:postgresql://db.example.org:5432/ledger", "ledger.import.source.username", "ledger_reader",
                "ledger.import.source.password", password))).bind("ledger.import.source", LegacySourceProperties.class).get();
        assertThat(bound.url()).isEqualTo("jdbc:postgresql://db.example.org:5432/ledger");
        assertThat(bound.username()).isEqualTo("ledger_reader");
        assertThat(bound.password()).isEqualTo(password);
        assertThat(bound.schema()).isEqualTo("ledger");
        assertThat(bound.toString()).doesNotContain(password);
        LegacySourceProperties other = new Binder(new MapConfigurationPropertySource(Map.of("ledger.import.source.url",
                "jdbc:postgresql://db.example.org:5432/ledger", "ledger.import.source.schema", "old_ledger")))
                .bind("ledger.import.source", LegacySourceProperties.class).get();
        assertThat(other.schema()).isEqualTo("old_ledger");
    }

    @Test
    @DisplayName("CLI-PRN-14: import-secrets-1x (the former secret-import-1x) is a command of the tool and no command of ledger-cli, the old name is nowhere, and token-generate --copy-to stays in ledger-cli")
    void cliPrn14_theNamesAfterTheMove() throws IOException {
        assertThat(ToolCommand.parse("import-secrets-1x")).contains(ToolCommand.IMPORT_SECRETS_1X);
        assertThat(ToolCommand.parse("secret-import-1x")).isEmpty();
        assertThat(CliCommand.parse("secret-import-1x")).isEmpty();
        assertThat(CliCommand.parse("import-secrets-1x")).isEmpty();
        assertThat(Stream.of(CliCommand.values()).map(CliCommand::cliName)).contains("token-generate");
        Properties cli = new Properties();
        try (InputStream stream = ToolCommandLineTest.class.getResourceAsStream("/messages.properties")) {
            assertThat(stream).isNotNull();
            cli.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        assertThat(cli.getProperty(CliCommand.TOKEN_GENERATE.usageKey())).startsWith("token-generate <name>").contains("--copy-to=<name>");
        assertThat(bundle().getProperty(ToolCommand.IMPORT_SECRETS_1X.usageKey())).startsWith("import-secrets-1x ");
        assertThat(bundle().stringPropertyNames()).noneMatch(key -> key.contains("secret-import-1x"));
    }
}
