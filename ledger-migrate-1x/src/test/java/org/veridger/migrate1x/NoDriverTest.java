// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.cli.CliCommand;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.ExitStatus;
import org.veridger.migrate1x.support.EnglishMessages;
import org.veridger.migrate1x.support.RecordingOutput;
import org.veridger.migrate1x.support.RequiresOwnerOnlyStorage;
import org.veridger.migrate1x.support.ScriptedServiceControl;
import org.veridger.migrate1x.support.ToolExtension;
import org.veridger.migrate1x.support.ToolExtension.Outcome;
import org.veridger.migrate1x.support.ToolExtension.Tool;
import org.veridger.migrate1x.tool.ToolCommand;
import org.veridger.migrate1x.wiring.Ledger;

/**
 * M1X-022 and CLI-PRN-13 for the tool: without a registered JDBC driver the two commands that use the database
 * ({@code import-1x}, {@code retire-1x}) end in DRIVER_NOT_CONFIGURED (exit 1) from the one place that answers an absent bean, and
 * the two that do not ({@code stop-1x}, {@code import-secrets-1x}) run. {@code ledger-cli} does not list the commands of the tool.
 * The same case for the commands of {@code ledger-cli} is {@code NoDriverTest} there (CLI-015).
 */
@ExtendWith({ OutputCaptureExtension.class, ToolExtension.class, EnglishMessages.class })
class NoDriverTest {

    private static final String AGENT = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90";

    @TempDir
    Path tmp;

    @ParameterizedTest
    @ValueSource(strings = { "import-1x", "retire-1x" })
    @DisplayName("M1X-022: without a registered driver import-1x and retire-1x are DRIVER_NOT_CONFIGURED (exit 1), the message names driver-register, and no ledger or database bean is made")
    void m1x022_theDatabaseCommandsNeedADriver(String command, Tool tool, CapturedOutput captured) {
        Outcome result = tool.run(tmp.resolve("secrets"), null, new RecordingOutput(), command);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.DRIVER_NOT_CONFIGURED);
        assertThat(captured.getAll()).contains("driver-register").doesNotContain("Hikari");
        assertThat(result.context().getBeanFactory().getBeanNamesForType(Ledger.class)).isEmpty();
        assertThat(result.context().containsBean("dataSource")).isFalse();
    }

    @Test
    @DisplayName("M1X-022: stop-1x and import-secrets-1x need no driver: neither is DRIVER_NOT_CONFIGURED, stop-1x does its work on the unit directory and import-secrets-1x stores the token")
    @RequiresOwnerOnlyStorage
    void m1x022_theOtherCommandsRun(Tool tool, CapturedOutput captured) throws IOException {
        Path units = Files.createDirectories(tmp.resolve("units"));
        Outcome stop = tool.withServiceControl(new ScriptedServiceControl()).run(tmp.resolve("secrets-a"), null,
                new RecordingOutput(), "stop-1x", "--unit-dir=" + units);
        // nothing of 1.x is in the directory: the command ran and said so (it is no refusal for the missing driver)
        assertThat(stop.code()).doesNotContain(ErrorCode.DRIVER_NOT_CONFIGURED);
        assertThat(stop.code()).isPresent();

        Path secrets = tmp.resolve("secrets-b");
        Outcome secret = tool.withStandardInput("DBHUB_AUTH_TOKEN=" + AGENT + "\n").run(secrets, null, new RecordingOutput(),
                "import-secrets-1x", "--stdin");
        assertThat(secret.exitCode()).isZero();
        assertThat(secret.failure()).isNull();
        assertThat(Files.readString(secrets.resolve("mcp").resolve("ledger.mcp.token"))).isEqualTo(AGENT);
        assertThat(captured.getAll()).doesNotContain("DRIVER_NOT_CONFIGURED").doesNotContain("driver-register");
    }

    @Test
    @DisplayName("CLI-PRN-13: only import-1x and retire-1x of the tool use the database, ledger-cli lists none of the commands of the tool, and the refusal DRIVER_NOT_CONFIGURED is thrown in one place (DatabaseBeans) of the two modules, never copied into a command")
    void cliPrn13_oneAnswerForTheMissingDriver() throws IOException {
        assertThat(Stream.of(ToolCommand.values()).filter(ToolCommand::usesDatabase)).containsExactly(ToolCommand.IMPORT_1X,
                ToolCommand.RETIRE_1X);
        List<String> cliCommands = Stream.of(CliCommand.values()).map(CliCommand::cliName).toList();
        for (ToolCommand command : ToolCommand.values()) {
            assertThat(cliCommands).as(command.cliName()).doesNotContain(command.cliName());
            assertThat(CliCommand.parse(command.cliName())).as(command.cliName()).isEmpty();
        }
        Path root = Path.of(System.getProperty("ledger.docs.root"));
        List<String> throwers = new java.util.ArrayList<>();
        for (String module : List.of("ledger-cli", "ledger-migrate-1x")) {
            try (Stream<Path> sources = Files.walk(root.resolve(module).resolve("src/main/java"))) {
                for (Path source : sources.filter(file -> file.toString().endsWith(".java")).toList()) {
                    // the enum that declares the code and the comments that name it are no throw
                    if (Files.readString(source).contains("ErrorCode.DRIVER_NOT_CONFIGURED")) {
                        throwers.add(source.getFileName().toString());
                    }
                }
            }
        }
        assertThat(throwers).containsExactly("DatabaseBeans.java");
    }
}
