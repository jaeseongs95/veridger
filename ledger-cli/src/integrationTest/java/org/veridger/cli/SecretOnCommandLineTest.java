// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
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
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.EnglishMessages;
import org.veridger.cli.support.RecordingOutput;

/**
 * ARC-035, the CLI argument model: a secret is never given as an option of the
 * command line. The runner refuses an option that names a secret of the product, in every spelling that Spring Boot binds to the same
 * name, before any command runs. The refusal and everything printed hold the name of the secret and never its value. The
 * options with a dot that are no secret ({@code ledger.secrets.home}, a path) still pass. The tests name the new error code by its
 * name, so that they run (and fail) on the code before the fix.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class SecretOnCommandLineTest {

    /** The value that nothing may print, store or put into an exception. */
    private static final String VALUE = "Argv-Secret-Value-0123-unique";
    private static final String OIDC = "spring.security.oauth2.client.registration.<id>.client-secret";
    private static final String JSON = "spring.application.json";

    @TempDir
    Path tmp;

    /** An option (without the dashes) and the name of the secret that the refusal shows for it. */
    static Stream<Arguments> secretOptions() {
        return Stream.of(
                Arguments.of("ledger.jdbc.password", "ledger.jdbc.password"),
                Arguments.of("ledger.mcp.token", "ledger.mcp.token"),
                Arguments.of("ledger.admin.token", "ledger.admin.token"),
                Arguments.of("ledger.admin.agent-token", "ledger.admin.agent-token"),
                // the spellings of the relaxed binding of Spring Boot (case, camel case, underscore, a dash in the middle of a word)
                Arguments.of("LEDGER.JDBC.PASSWORD", "ledger.jdbc.password"),
                Arguments.of("ledger.mcp.Token", "ledger.mcp.token"),
                Arguments.of("ledger.admin.agentToken", "ledger.admin.agent-token"),
                Arguments.of("ledger.admin.agent_token", "ledger.admin.agent-token"),
                // the client secret of an OpenID Connect registration, whatever the id of the registration is
                Arguments.of("spring.security.oauth2.client.registration.google.client-secret", OIDC),
                Arguments.of("spring.security.oauth2.client.registration.my-idp.clientSecret", OIDC),
                Arguments.of("spring.security.oauth2.client.registration[google].client-secret", OIDC),
                Arguments.of("Spring.Security.OAuth2.Client.Registration.Second.CLIENT_SECRET", OIDC),
                // the JSON of settings that Spring Boot reads from the command line can carry every secret above
                Arguments.of(JSON, JSON));
    }

    /** The password that nothing may print, store or put into an exception when it is inside a URL. */
    private static final String URL_PASSWORD = "Url-Password-0123-unique";

    /** An option (any name) whose value is a JDBC URL with a password in it. */
    static Stream<Arguments> urlsWithPassword() {
        return Stream.of(
                Arguments.of("ledger.jdbc.url", "jdbc:postgresql://db.example/ledger?user=a&password=" + URL_PASSWORD),
                Arguments.of("some.other.url", "jdbc:postgresql://db.example/old?PASSWORD=" + URL_PASSWORD),
                Arguments.of("ledger.jdbc.url", "jdbc:postgresql://db.example/ledger?password=" + URL_PASSWORD + "&ssl=true"),
                Arguments.of("some.other.setting", "JDBC:sqlserver://db.example:1433;databaseName=x;password=" + URL_PASSWORD),
                Arguments.of("ledger.jdbc.url", "jdbc:h2:mem:x;user=a; Password =" + URL_PASSWORD),
                Arguments.of("ledger.jdbc.url", "jdbc:postgresql://u:" + URL_PASSWORD + "@db.example/ledger"),
                Arguments.of("jdbc-url", "jdbc:postgresql://db.example/ledger?user=a&password=" + URL_PASSWORD));
    }

    /** JDBC URLs (and one value that is no JDBC URL) without a password: they pass the runner. */
    static Stream<String> urlsWithoutPassword() {
        return Stream.of("jdbc:postgresql://db.example/ledger?user=x&ssl=true",
                "jdbc:postgresql://db.example/ledger?user=x&passwordFile=/etc/veridger/pgpass",
                "jdbc:sqlserver://db.example:1433;databaseName=x;user=a", "jdbc:postgresql://u@db.example/ledger",
                "https://u:p@db.example/ledger?password=x");
    }

    private static String assignment(String option) {
        // the value of the JSON option is a JSON object that holds the secret under the key of the setting
        String value = JSON.equals(option) ? "{\"ledger\":{\"mcp\":{\"token\":\"" + VALUE + "\"}}}" : VALUE;
        return "--" + option + "=" + value;
    }

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.withStandardInput("typed-secret\n").run(tmp.resolve("secrets"), null, output, args);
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
    @DisplayName("(ARC-035) a secret of the product given as an option (each name, its relaxed spellings, the client secret of any OpenID Connect registration, spring.application.json) is refused before the command runs: exit 2 SECRET_ON_COMMAND_LINE naming the secret, nothing is stored, and the value is in no output, log or exception")
    void aSecretOptionIsRefusedBeforeTheCommandRuns(String option, String name, Cli cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();

        // secret-set would store the line of its standard input: it must not run
        Outcome result = run(cli, output, "secret-set", "ledger.mcp.token", "--stdin", assignment(option));

        assertRefused(result, name);
        assertThat(tmp.resolve("secrets").resolve("mcp").resolve("ledger.mcp.token")).doesNotExist();
        assertNoValue(result, captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9056")
    @Test
    @DisplayName("the refusal comes before the command is looked up and before any command runs: no word, an unknown word, a command that needs no database, one that needs the database and one that stores are refused alike (exit 2)")
    void theRefusalComesBeforeEveryCommand(Cli cli, CapturedOutput captured) {
        for (String[] line : List.of(new String[] {}, new String[] { "no-such-command" }, new String[] { "mcp-check" },
                new String[] { "migrate" }, new String[] { "secret-set", "ledger.jdbc.password", "--stdin" })) {
            RecordingOutput output = new RecordingOutput();
            List<String> all = new ArrayList<>(List.of(line));
            all.add(assignment("ledger.jdbc.password"));

            Outcome result = run(cli, output, all.toArray(String[]::new));

            assertRefused(result, "ledger.jdbc.password");
            assertNoValue(result, captured, output);
        }
        assertThat(tmp.resolve("secrets").resolve("common").resolve("ledger.jdbc.password")).doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9057")
    @Test
    @DisplayName("the usage text of the report lists the commands without a secret option: mcp-check has --url and --oauth, and no text shows --ledger.mcp.token or --ledger.jdbc.password")
    void theReportListsTheCommandsWithoutAnArgvSecret(Cli cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(cli, output, "mcp-check", assignment("ledger.mcp.token"));

        assertRefused(result, "ledger.mcp.token");
        assertThat(captured.getAll()).contains("secret-set").contains("mcp-check [--url=<url>] [--oauth]")
                .doesNotContain("--ledger.mcp.token").doesNotContain("--ledger.jdbc.password");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9058")
    @Test
    @DisplayName("the same command with a setting that is no secret passes the runner: mcp-check with --ledger.secrets.home goes on and ends at MCP_TOKEN_MISSING (exit 1), not at the refusal")
    void aPlainSettingPassesTheRunner(Cli cli) {
        RecordingOutput output = new RecordingOutput();
        String home = tmp.resolve("home").toString().replace('\\', '/');

        Outcome result = run(cli, output, "mcp-check", "--ledger.secrets.home=" + home, "--ledger.secrets.instance=other");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.MCP_TOKEN_MISSING);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9059")
    @ParameterizedTest(name = "[{index}] --{0}")
    @MethodSource("urlsWithPassword")
    @DisplayName("(ARC-035) an option of any name whose value is a JDBC URL with a password in it (?password=, &PASSWORD=, ;password=, user:password@) is refused before the command runs: exit 2 SECRET_ON_COMMAND_LINE naming the option, nothing is stored, and the password is in no output, log or exception")
    void aUrlWithAPasswordIsRefused(String option, String url, Cli cli, CapturedOutput captured) {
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
    @ParameterizedTest(name = "[{index}] {0}")
    @MethodSource("urlsWithoutPassword")
    @DisplayName("a JDBC URL without a password (?user=x&ssl=true, passwordFile=, ;user=, user without a password, a value that is no JDBC URL) passes the runner: mcp-check goes on and ends at MCP_TOKEN_MISSING (exit 1), not at the refusal")
    void aUrlWithoutAPasswordPasses(String url, Cli cli) {
        Outcome result = run(cli, new RecordingOutput(), "mcp-check", "--ledger.jdbc.url=" + url);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ErrorCode.MCP_TOKEN_MISSING);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9061")
    @Test
    @DisplayName("the refusal says the secret by its name and how to store it, in English and in Korean: secret-set stores it, an option never does")
    void theRefusalTextPointsToTheSecretStore(Cli cli, CapturedOutput captured) {
        Outcome english = run(cli, new RecordingOutput(), "mcp-check", assignment("ledger.mcp.token"));
        assertRefused(english, "ledger.mcp.token");
        assertThat(captured.getAll()).contains("The option ledger.mcp.token is a secret").contains("secret-set ledger.mcp.token")
                .contains("Nothing was run");

        LocaleContextHolder.setLocale(Locale.KOREAN);
        try {
            Outcome korean = run(cli, new RecordingOutput(), "mcp-check", assignment(JSON));
            assertRefused(korean, JSON);
            assertThat(captured.getAll()).contains("옵션 " + JSON).contains("secret-set ledger.mcp.token")
                    .contains("아무것도 실행하지 않았습니다").doesNotContain(VALUE);
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    private static Properties bundle(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream stream = new ClassPathResource(name).getInputStream()) {
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return properties;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9062")
    @Test
    @DisplayName("no text of either bundle offers a secret as an option: the usage line of mcp-check and MCP_TOKEN_MISSING name secret-set ledger.mcp.token only, and no value of a bundle spells --ledger.<secret>=")
    void noTextOffersASecretOnTheCommandLine() throws IOException {
        Pattern argvSecret = Pattern.compile("--(ledger\\.(jdbc\\.password|mcp\\.token|admin\\.token|"
                + "admin\\.agent-token)|spring\\.security\\.oauth2\\.client\\.registration\\.\\S*client-secret|spring\\.application\\.json)");
        for (String file : List.of("messages.properties", "messages_ko.properties")) {
            Properties messages = bundle(file);

            assertThat(messages.getProperty("usage.mcp-check")).as(file).contains("mcp-check [--url=<url>] [--oauth]")
                    .contains("secret-set ledger.mcp.token");
            assertThat(messages.getProperty(ErrorCode.MCP_TOKEN_MISSING.messageKey())).as(file)
                    .contains("secret-set ledger.mcp.token");
            assertThat(messages.getProperty("error.SECRET_ON_COMMAND_LINE")).as(file).contains("{0}")
                    .contains("secret-set");
            for (String key : messages.stringPropertyNames()) {
                assertThat(argvSecret.matcher(messages.getProperty(key)).find()).as("%s of %s", key, file).isFalse();
            }
        }
    }
}
