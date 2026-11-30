// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.ErrorKey;
import org.veridger.cli.ExitStatus;
import org.veridger.migrate1x.support.EnglishMessages;
import org.veridger.migrate1x.support.RecordingOutput;
import org.veridger.migrate1x.support.ToolExtension;
import org.veridger.migrate1x.support.ToolExtension.Outcome;
import org.veridger.migrate1x.support.ToolExtension.Tool;

/**
 * I0131-07 (ARC-035; defect PG_LEDGER_MCP-I-0131): the migration tool runs on the runner of {@code ledger-cli}, so a secret given
 * as an option of its command line is refused before the command runs, as it is in {@code ledger-cli}: the password of the 1.x
 * source ({@code ledger.import.source.password}) in the first place, and the other secrets of the product too.
 */
@ExtendWith({ OutputCaptureExtension.class, ToolExtension.class, EnglishMessages.class })
class SecretOnCommandLineTest {

    /** The value that nothing may print or put into an exception. */
    private static final String VALUE = "Source-Password-4711-unique";

    @TempDir
    Path tmp;

    private Outcome run(Tool tool, RecordingOutput output, String... args) {
        return tool.run(tmp.resolve("secrets"), null, output, args);
    }

    @Test
    @DisplayName("I0131-07 import-1x with --ledger.import.source.password=<value> (also in another spelling) or another secret as an option is refused before the command runs: exit 2 SECRET_ON_COMMAND_LINE naming the secret, nothing is printed and the value is in no output or exception")
    void aSecretOptionIsRefusedByTheMigrationTool(Tool tool, CapturedOutput captured) {
        for (String[] line : List.of(
                new String[] { "ledger.import.source.password", "ledger.import.source.password" },
                new String[] { "ledger.import.source.pass-word", "ledger.import.source.password" },
                new String[] { "ledger.jdbc.password", "ledger.jdbc.password" })) {
            RecordingOutput output = new RecordingOutput();

            Outcome result = run(tool, output, "import-1x", "--verify-only", "--" + line[0] + "=" + VALUE);

            assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            // by name: the code is the one that the fix adds, so that the test runs (and fails) on the code before the fix
            assertThat(result.code().map(ErrorKey::name)).contains("SECRET_ON_COMMAND_LINE");
            assertThat(result.refusal().orElseThrow().arguments()).containsExactly(line[1]);
            assertThat(output.info()).isEmpty();
            assertThat(captured.getAll()).doesNotContain(VALUE).contains("secret-set");
            for (Throwable cause = result.failure(); cause != null; cause = cause.getCause()) {
                assertThat(String.valueOf(cause.getMessage())).doesNotContain(VALUE);
            }
        }
    }

    @Test
    @DisplayName("I0131-07 a setting that is no secret still passes the runner of the tool: import-1x with --ledger.secrets.instance goes on to its own refusal (DRIVER_NOT_CONFIGURED: no registered driver), not to SECRET_ON_COMMAND_LINE")
    void aPlainSettingStillPasses(Tool tool) {
        Outcome result = run(tool, new RecordingOutput(), "import-1x", "--ledger.secrets.instance=other");

        assertThat(result.code()).contains(ErrorCode.DRIVER_NOT_CONFIGURED);
    }

    @Test
    @DisplayName("I0131-12 import-1x with a JDBC URL that holds a password as the value of an option (?password=, &PASSWORD=, ;password=, user:password@; the option may have any name) is refused before the command runs: exit 2 SECRET_ON_COMMAND_LINE naming the option, nothing printed, the password in no output or exception; a URL without a password passes the runner")
    void aUrlWithAPasswordIsRefusedByTheMigrationTool(Tool tool, CapturedOutput captured) {
        String urlPassword = "Url-Password-0123-unique";
        for (String[] line : List.of(
                new String[] { "ledger.jdbc.url", "jdbc:postgresql://old.example/ledger?user=a&password=" + urlPassword },
                new String[] { "some.other.setting", "jdbc:postgresql://old.example/ledger?PASSWORD=" + urlPassword },
                new String[] { "ledger.jdbc.url", "jdbc:sqlserver://old.example:1433;databaseName=x;password=" + urlPassword },
                new String[] { "ledger.jdbc.url", "jdbc:postgresql://u:" + urlPassword + "@old.example/ledger" })) {
            RecordingOutput output = new RecordingOutput();

            Outcome result = run(tool, output, "import-1x", "--verify-only", "--" + line[0] + "=" + line[1]);

            assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            // by name: the code is the one that the fix adds, so that the test runs (and fails) on the code before the fix
            assertThat(result.code().map(ErrorKey::name)).contains("SECRET_ON_COMMAND_LINE");
            assertThat(result.refusal().orElseThrow().arguments()).containsExactly(line[0]);
            assertThat(output.info()).isEmpty();
            assertThat(captured.getAll()).doesNotContain(urlPassword);
            for (Throwable cause = result.failure(); cause != null; cause = cause.getCause()) {
                assertThat(String.valueOf(cause.getMessage())).doesNotContain(urlPassword);
            }
        }

        Outcome plain = run(tool, new RecordingOutput(), "import-1x", "--some.other.setting=jdbc:postgresql://old.example/ledger?user=x&ssl=true");

        assertThat(plain.code()).contains(ErrorCode.DRIVER_NOT_CONFIGURED);
    }
}
