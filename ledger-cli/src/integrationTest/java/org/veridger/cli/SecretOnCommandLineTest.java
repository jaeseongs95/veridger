// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ProgramExtension.Program;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.ErrorKey;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.UsageException;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;

/**
 * ARC-035, the CLI argument model: a secret is never given as an option of the
 * command line. The runner refuses an option that names a secret of the product, in every spelling that Spring Boot binds to the same
 * name, before any command runs. The refusal and everything printed hold the name of the secret and never its value. The
 * options with a dot that are no secret ({@code ledger.secrets.home}, a path) still pass. Which names and values are secrets, in
 * every spelling, is {@code SecretOptionsTest}; here a start of the program shows what becomes of one.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, ProgramExtension.class, EnglishMessages.class })
class SecretOnCommandLineTest {

    /** The value that nothing may print, store or put into an exception. */
    private static final String VALUE = "Argv-Secret-Value-0123-unique";
    private static final String JSON = "spring.application.json";

    @TempDir
    Path tmp;

    /** An option (without the dashes) and the name of the secret that the refusal shows for it. */
    static Stream<Arguments> secretOptions() {
        return Stream.of(
                Arguments.of("ledger.jdbc.password", "ledger.jdbc.password"),
                // the tokens that a pipeline or a login gives to a command of the client
                Arguments.of("token", "token"),
                Arguments.of("ci-token", "ci-token"),
                Arguments.of("oidc-token", "oidc-token"),
                Arguments.of("veridger.ci.token", "VERIDGER_CI_TOKEN"),
                Arguments.of("veridger.oidc.token", "VERIDGER_OIDC_TOKEN"),
                // the JSON of settings that Spring Boot reads from the command line can carry every secret above
                Arguments.of(JSON, JSON));
    }

    /** The password that nothing may print, store or put into an exception when it is inside a URL. */
    private static final String URL_PASSWORD = "Url-Password-0123-unique";

    /** An option (any name) whose value is a JDBC URL with a password in it. */
    static Stream<Arguments> urlsWithPassword() {
        return Stream.of(
                Arguments.of("ledger.jdbc.url", "jdbc:postgresql://db.example/ledger?user=a&password=" + URL_PASSWORD),
                Arguments.of("jdbc-url", "jdbc:postgresql://db.example/ledger?user=a&password=" + URL_PASSWORD));
    }

    private static String assignment(String option) {
        // the value of the JSON option is a JSON object that holds the secret under the key of the setting
        String value = JSON.equals(option) ? "{\"ledger\":{\"mcp\":{\"token\":\"" + VALUE + "\"}}}" : VALUE;
        return "--" + option + "=" + value;
    }

    private Outcome run(Program cli, RecordingOutput output, String... args) {
        return cli.run(tmp.resolve("secrets"), "typed-secret\n", output, args);
    }

    private static void assertRefused(Outcome result, String name) {
        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        // by name: the code is the one that the fix adds
        assertThat(result.code().map(ErrorKey::name)).contains("SECRET_ON_COMMAND_LINE");
        assertThat(result.refusal().orElseThrow()).isInstanceOf(UsageException.class);
        assertThat(result.refusal().orElseThrow().arguments()).containsExactly(name);
    }

    private static void assertNoValue(Outcome result, CapturedOutput captured, RecordingOutput output) {
        assertThat(captured.getAll()).doesNotContain(VALUE);
        assertThat(output.info()).doesNotContain(VALUE);
        for (Throwable cause = result.failure(); cause != null; cause = cause.getCause()) {
            assertThat(String.valueOf(cause.getMessage())).doesNotContain(VALUE);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9055")
    @ParameterizedTest(name = "[{index}] --{0}")
    @MethodSource("secretOptions")
    @DisplayName("(ARC-035) a secret of the product given as an option, by its name or inside spring.application.json, is refused before the command runs: exit 2 SECRET_ON_COMMAND_LINE naming the secret, nothing is stored, and the value is in no output, log or exception")
    void aSecretOptionIsRefusedBeforeTheCommandRuns(String option, String name, Program cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();

        // secret-set would store the line of its standard input: it must not run
        Outcome result = run(cli, output, "secret-set", "ledger.mcp.token", "--stdin", assignment(option));

        assertRefused(result, name);
        assertThat(tmp.resolve("secrets").resolve("mcp").resolve("ledger.mcp.token")).doesNotExist();
        assertNoValue(result, captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9056")
    @Test
    @DisplayName("the refusal comes before the command is looked up and before any command runs: no word, an unknown word and a command that needs the database are refused alike (exit 2)")
    void theRefusalComesBeforeEveryCommand(Program cli, CapturedOutput captured) {
        for (String[] line : List.of(new String[] {}, new String[] { "no-such-command" },
                new String[] { "migrate" })) {
            RecordingOutput output = new RecordingOutput();
            List<String> all = new ArrayList<>(List.of(line));
            all.add(assignment("ledger.jdbc.password"));

            Outcome result = run(cli, output, all.toArray(String[]::new));

            if (line.length == 0 || "no-such-command".equals(line[0])) {
                // no application starts for a line without a command: the report is all there is
                assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
                assertThat(captured.getAll()).contains("The option ledger.jdbc.password is a secret");
            } else {
                assertRefused(result, "ledger.jdbc.password");
            }
            assertNoValue(result, captured, output);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9058")
    @Test
    @DisplayName("the same command with a setting that is no secret passes the runner: mcp-check with --ledger.secrets.home goes on and ends at MCP_TOKEN_MISSING (exit 1), not at the refusal")
    void aPlainSettingPassesTheRunner(Program cli) {
        RecordingOutput output = new RecordingOutput();
        String home = tmp.resolve("home").toString().replace('\\', '/');

        Outcome result = run(cli, output, "mcp-check", "--ledger.secrets.home=" + home, "--ledger.secrets.instance=other");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ClientErrorCode.MCP_TOKEN_MISSING);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9059")
    @ParameterizedTest(name = "[{index}] --{0}")
    @MethodSource("urlsWithPassword")
    @DisplayName("(ARC-035) an option of any name whose value is a JDBC URL with a password in it is refused before the command runs: exit 2 SECRET_ON_COMMAND_LINE naming the option, nothing is stored, and the password is in no output, log or exception")
    void aUrlWithAPasswordIsRefused(String option, String url, Program cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "secret-set", "ledger.mcp.token", "--stdin", "--" + option + "=" + url);

        assertRefused(result, option);
        assertThat(tmp.resolve("secrets").resolve("mcp").resolve("ledger.mcp.token")).doesNotExist();
        assertThat(captured.getAll()).doesNotContain(URL_PASSWORD);
        assertThat(output.info()).doesNotContain(URL_PASSWORD);
        for (Throwable cause = result.failure(); cause != null; cause = cause.getCause()) {
            assertThat(String.valueOf(cause.getMessage())).doesNotContain(URL_PASSWORD);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9060")
    @Test
    @DisplayName("a JDBC URL without a password passes the runner: mcp-check goes on and ends at MCP_TOKEN_MISSING (exit 1), not at the refusal")
    void aUrlWithoutAPasswordPasses(Program cli) {
        Outcome result = run(cli, new RecordingOutput(), "mcp-check",
                "--ledger.jdbc.url=jdbc:postgresql://db.example/ledger?user=x&passwordFile=/etc/veridger/pgpass");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ClientErrorCode.MCP_TOKEN_MISSING);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9061")
    @Test
    @DisplayName("the refusal says the secret by its name and how to store it: secret-set stores it, "
            + "an option never does; the usage text below it shows mcp-check with --url and --oauth and no secret option")
    void theRefusalTextPointsToTheSecretStore(Program cli, CapturedOutput captured) {
        Outcome english = run(cli, new RecordingOutput(), "mcp-check", assignment("ledger.mcp.token"));
        assertRefused(english, "ledger.mcp.token");
        assertThat(captured.getAll()).contains("The option ledger.mcp.token is a secret").contains("secret-set ledger.mcp.token")
                .contains("Nothing was run").contains("mcp-check [--url=<url>] [--oauth]")
                .doesNotContain("--ledger.mcp.token").doesNotContain("--ledger.jdbc.password");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9062")
    @Test
    @DisplayName("the usage line of mcp-check, MCP_TOKEN_MISSING and the refusal of a secret option name secret-set in both "
            + "bundles")
    void theTextsOfBothBundlesNameSecretSet() {
        assertThat(Bundles.KOREAN.load().getProperty("error.SECRET_ON_COMMAND_LINE")).contains("아무것도 실행하지 않았습니다");
        for (Bundles bundle : Bundles.values()) {
            Properties messages = bundle.load();

            assertThat(messages.getProperty("usage.mcp-check")).as(bundle.name()).contains("mcp-check [--url=<url>] [--oauth]")
                    .contains("secret-set ledger.mcp.token");
            assertThat(messages.getProperty(ClientErrorCode.MCP_TOKEN_MISSING.messageKey())).as(bundle.name())
                    .contains("secret-set ledger.mcp.token");
            assertThat(messages.getProperty("error.SECRET_ON_COMMAND_LINE")).as(bundle.name()).contains("{0}")
                    .contains("secret-set");
        }
    }
}
