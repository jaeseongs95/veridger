// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.servertool.support.CliExtension;
import org.veridger.servertool.support.CliExtension.Cli;
import org.veridger.servertool.support.TestLedgerDatabase;

/**
 * INS-011 and SET-016: the wrong command lines of {@code migrate} and {@code setup}, which are refused before anything is changed.
 * They share one empty schema, which has to be as empty after each of them.
 */
@VeridgerKind("INT")
@ExtendWith({ CliExtension.class, EnglishMessages.class })
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MigrateAndSetupUsageTest {

    @TempDir
    Path tmp;

    private final TestLedgerDatabase database;

    MigrateAndSetupUsageTest() {
        database = TestLedgerDatabase.empty();
    }

    @AfterEach
    void nothingWasMigrated() {
        assertThat(database.jdbc().sql("SELECT table_name FROM information_schema.tables WHERE table_schema = ?")
                .param(database.schemaName()).query(String.class).list()).as("nothing was migrated").isEmpty();
    }

    @AfterAll
    void close() {
        database.close();
    }

    private static Cli configured(Cli cli, TestLedgerDatabase database) {
        return cli.withDatabase(database.dataSource()).withApplicationAccount(database.applicationDataSource(true))
                .withArguments("--ledger.schema.name=" + database.schemaName()).asProcessUser("alice");
    }

    /** The start reads the owner account and its password; every other wrong line is one more line of the open program. */
    private Outcome run(Cli cli, OpenCli program, String... line) {
        boolean readByTheStart = Stream.of(line).anyMatch(word -> word.startsWith("--owner-account") || "--stdin".equals(word));
        return readByTheStart ? configured(cli, database).run(tmp.resolve("secrets"), null, new RecordingOutput(), line)
                : program.run(new RecordingOutput(), line);
    }

    static Stream<Arguments> migrateRefusals() {
        return Stream.of(
                Arguments.of(new String[] { "migrate", "--app-account=a;b" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "migrate", "--app-account=a b" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "migrate", "--app-account=1abc" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "migrate", "--app-account" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "migrate", "--owner-account" }, ErrorCode.MISSING_OPTION_VALUE),
                // SEC-025: --stdin gives the password of the owner account, so it needs the account and takes no value
                Arguments.of(new String[] { "migrate", "--app-account=APP_X", "--stdin" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "migrate", "--mcp-account=a" }, ErrorCode.UNKNOWN_OPTION));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9021")
    @ParameterizedTest
    @MethodSource("migrateRefusals")
    @DisplayName("INS-011 a name that is not a plain account name or a blank option is refused (exit 2) before anything is changed")
    void ins011_usageRefusals(String[] line, ErrorKey code, Cli cli, OpenCli program) {
        Outcome result = run(cli, program, line);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(code);
    }

    static Stream<Arguments> setupRefusals() {
        return Stream.of(
                Arguments.of(new String[] { "setup", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "setup", "--app-account=a;b" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "setup", "--app-account" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "setup", "--owner-account" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "setup", "--stdin" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "setup", "--mcp-account=a" }, ErrorCode.UNKNOWN_OPTION));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9089")
    @ParameterizedTest
    @MethodSource("setupRefusals")
    @DisplayName("SET-016 setup takes the options of migrate and refuses a wrong command line (exit 2) before anything is changed")
    void set016_usageRefusals(String[] line, ErrorKey code, Cli cli, OpenCli program) {
        Outcome result = run(cli, program, line);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(code);
    }
}
