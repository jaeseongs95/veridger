// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.cli.support.CliExtension;
import org.veridger.cli.support.CliExtension.Cli;
import org.veridger.cli.support.CliExtension.Outcome;
import org.veridger.cli.support.RecordingOutput;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.core.io.ClassPathResource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.support.CliExtension.OpenCli;

/**
 * CLI-001, CLI-002 and CLI-039: the command line itself. No database is involved: the usage and the refusals of the
 * arguments come before any database work.
 *
 * <p>A refused command line is started once and what it printed is kept: the tests that look at the same line look at that run.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class })
class UsageTest {

    /** What a start of the application with a refused command line left; the outcome is kept without the closed application. */
    private record RefusedStart(Outcome outcome, String printed) {
    }

    private static final Map<List<String>, RefusedStart> REFUSED_IN_ENGLISH = new ConcurrentHashMap<>();

    @TempDir
    Path tmp;

    private static Properties bundle(String name) throws IOException {
        Properties properties = new Properties();
        try (var stream = new ClassPathResource(name).getInputStream()) {
            properties.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        return properties;
    }

    private Outcome run(Cli cli, String... args) {
        return cli.run(tmp.resolve("secrets"), null, new RecordingOutput(), args);
    }

    /** The start with this line in English: the first test that asks for the line makes it. */
    private RefusedStart refusedInEnglish(Cli cli, CapturedOutput captured, String... line) {
        return REFUSED_IN_ENGLISH.computeIfAbsent(List.of(line), _ -> {
            LocaleContextHolder.setLocale(Locale.ENGLISH);
            try {
                Outcome outcome = run(cli, line);
                return new RefusedStart(new Outcome(outcome.exitCode(), outcome.failure(), null), captured.getAll());
            } finally {
                LocaleContextHolder.resetLocaleContext();
            }
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9092")
    @Test
    @DisplayName("CLI-001 no argument is MISSING_COMMAND, an unknown command (also the dropped category-add) is UNKNOWN_COMMAND: exit 2 and the usage text lists every command, in English")
    void usageListsEveryCommandInEnglish(Cli cli, CapturedOutput captured) throws IOException {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            Outcome none = run(cli);
            assertThat(none.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(none.code()).contains(ErrorCode.MISSING_COMMAND);
            String usage = captured.getAll();
            assertThat(usage).contains(bundle("messages.properties").getProperty("usage.header"));
            for (CliCommand command : CliCommand.values()) {
                assertThat(usage).as("usage line of %s", command.cliName())
                        .contains(bundle("messages.properties").getProperty(command.usageKey()));
            }

            Outcome unknown = run(cli, "category-add", "DEFECT_CATEGORY", "X");
            assertThat(unknown.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(unknown.code()).contains(ErrorCode.UNKNOWN_COMMAND);
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9093")
    @Test
    @DisplayName("CLI-001 the usage text of the Korean bundle lists every command too")
    void usageListsEveryCommandInKorean(Cli cli, CapturedOutput captured) throws IOException {
        LocaleContextHolder.setLocale(Locale.KOREAN);
        try {
            Outcome none = run(cli);

            assertThat(none.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            String usage = captured.getAll();
            Properties korean = bundle("messages_ko.properties");
            assertThat(usage).contains(korean.getProperty("usage.header"));
            for (CliCommand command : CliCommand.values()) {
                assertThat(usage).as("usage line of %s", command.cliName()).contains(korean.getProperty(command.usageKey()));
            }
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9094")
    @Test
    @DisplayName("FIX-DOC-02 no Korean usage line runs a closing bracket of the options into the first word of its text")
    void koreanUsageLinesHaveASpaceAfterTheClosingBracket() throws IOException {
        Properties korean = bundle("messages_ko.properties");
        for (String key : korean.stringPropertyNames()) {
            if (key.startsWith("usage.")) {
                assertThat(korean.getProperty(key)).as(key).doesNotContainPattern("]\\p{L}");
            }
        }
    }

    /** FUP-USG-01/02: the output has the header and the usage line of this command, and the line of no other command. */
    private static void assertUsageOfOnly(String output, CliCommand failed, Properties messages) {
        assertThat(output).as("header").contains(messages.getProperty("usage.header"));
        assertThat(output).as("usage line of %s", failed.cliName()).contains(messages.getProperty(failed.usageKey()));
        for (CliCommand other : CliCommand.values()) {
            if (other != failed) {
                assertThat(output).as("usage line of %s, which did not fail", other.cliName())
                        .doesNotContain(messages.getProperty(other.usageKey()));
            }
        }
    }

    /** FUP-USG-01/04: command lines that are refused after the command is known (the command is the first word). */
    static Stream<Arguments> refusedKnownCommands() {
        return Stream.concat(refusedCommandLines(), Stream.of(
                Arguments.of(new String[] { "render-deploy" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "render-deploy", "--bogus=1" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "grant", "claude:a", "p" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "secret-set", "name", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "secret-set", "name", "--force" }, ErrorCode.UNKNOWN_OPTION)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9095")
    @ParameterizedTest(name = "{0} is {1}")
    @MethodSource("refusedKnownCommands")
    @DisplayName("FUP-USG-01 / FUP-USG-05 a usage error after the command is known prints the usage line of that command only, in English (FUP-USG-04: the deploy commands and the commands of the database too)")
    void aKnownCommandShowsItsOwnUsage(String[] line, ErrorCode expected, Cli cli, CapturedOutput captured) throws IOException {
        RefusedStart refused = refusedInEnglish(cli, captured, line);

        assertThat(refused.outcome().exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(refused.outcome().code()).contains(expected);
        assertUsageOfOnly(refused.printed(), CliCommand.parse(line[0]).orElseThrow(), bundle("messages.properties"));
        // FUP-USG-05: the refusal carries the command
        assertThat(((UsageException) refused.outcome().refusal().orElseThrow()).command())
                .contains(CliCommand.parse(line[0]).orElseThrow());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9096")
    @ParameterizedTest(name = "{0} is {1}")
    @MethodSource("refusedKnownCommands")
    @DisplayName("FUP-USG-02 the same in Korean: the Korean header and the Korean usage line of that command only")
    void aKnownCommandShowsItsOwnUsageInKorean(String[] line, ErrorCode expected, OpenCli program)
            throws IOException {
        LocaleContextHolder.setLocale(Locale.KOREAN);
        try {
            Outcome result = program.run(new RecordingOutput(), line);

            assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(result.code()).contains(expected);
            assertUsageOfOnly(program.report(result), CliCommand.parse(line[0]).orElseThrow(), bundle("messages_ko.properties"));
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9097")
    @ParameterizedTest(name = "{0}")
    @MethodSource("noKnownCommand")
    @DisplayName("FUP-USG-03 / FUP-USG-05 without a command, or with a word that is no command, the list of every command is shown (the user has to choose one)")
    void withoutAKnownCommandEveryCommandIsListed(String[] line, ErrorCode expected, Cli cli, CapturedOutput captured)
            throws IOException {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            Outcome result = run(cli, line);

            assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
            assertThat(result.code()).contains(expected);
            // FUP-USG-05: no command is known, so the refusal carries none
            assertThat(((UsageException) result.refusal().orElseThrow()).command()).isEmpty();
            for (CliCommand command : CliCommand.values()) {
                assertThat(captured.getAll()).as("usage line of %s", command.cliName())
                        .contains(bundle("messages.properties").getProperty(command.usageKey()));
            }
        } finally {
            LocaleContextHolder.resetLocaleContext();
        }
    }

    static Stream<Arguments> noKnownCommand() {
        return Stream.of(
                Arguments.of(new String[0], ErrorCode.MISSING_COMMAND),
                Arguments.of(new String[] { "category-add", "X" }, ErrorCode.UNKNOWN_COMMAND),
                Arguments.of(new String[] { "SECRET-SET", "x" }, ErrorCode.UNKNOWN_COMMAND),
                Arguments.of(new String[] { "secret-get", "x" }, ErrorCode.UNKNOWN_COMMAND));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9098")
    @Test
    @DisplayName("CLI-001 the usage text names the commands of the owner tool (changed by install, INS-029: token-generate follows secret-set and render-deploy ends the list; INS-044: prepare-host ends the list; PCS: seal-host is gone; SETUP: setup follows migrate and install-default ends the list; PCS: tls-issue and tls-renew are gone; PSK: passkey-code follows token-list; ATA: the three attachment commands follow grants; TCM: tests-convert follows attachments-download, tests-upload, tests-status and tests-sync follow it; CVL: criterion-version-links follows setup; PAT: project-attr-set follows project-add)")
    void theCommandSetIsTheOneOfThePlan() {
        assertThat(Stream.of(CliCommand.values()).map(CliCommand::cliName)).containsExactly("secret-set",
                "token-generate", "driver-register", "migrate", "setup", "criterion-version-links", "passkey-code", "project-add", "project-attr-set",
                "code-set",
                "codes", "grant", "revoke", "grants", "host-key-register", "host-key-revoke", "host-key-list", "oauth-client-add", "oauth-client-list", "oauth-grant-list", "oauth-client-revoke", "oauth-grant-revoke", "oauth-key-retire", "oauth-setting", "oauth-key-rotate", "attachments-check", "attachments-rekey", "attachments-key-create",
                "attachments-prepare", "attachments-send", "attachments-upload", "attachments-download", "tests-convert", "tests-scan", "tests-upload", "tests-status", "tests-sync", "tests-migrate",
                "rules-publish", "rules-export", "rules-import", "rule-set",
                "mcp-check", "render-deploy", "prepare-host", "install-default", "install", "host-update");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9099")
    @Test
    @DisplayName("CLI-002 a command starts no web server: the application is not a web application and has no server port")
    void noServerPort(Cli cli) {
        Outcome result = run(cli);

        assertThat(result.context()).isNotNull();
        assertThat(result.context().getEnvironment().getProperty("spring.main.web-application-type")).isEqualTo("none");
        assertThat(result.context().getEnvironment().getProperty("local.server.port")).isNull();
        assertThat(result.context().getClass().getName()).doesNotContain("Web");
    }

    static Stream<Arguments> refusedCommandLines() {
        return Stream.of(
                Arguments.of(new String[] { "migrate", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "project-add", "e2e", "E2E" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "project-add", "e2e", "E2E", "title", "more" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "project-attr-set", "e2e" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "project-attr-set", "e2e", "kind" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "code-set", "ISSUE_CATEGORY", "BUG" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "code-set", "G", "C", "n", "d", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "code-set", "G", "C", "n", "--sort=abc" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "code-set", "G", "C", "n", "--sort" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "code-set", "G", "C", "n", "--inactive=yes" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "code-set", "G", "C", "n", "--bogus=1" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "codes", "A", "B" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "grant", "claude:a", "p" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "grant", "claude:a", "p", "issue_create", "--note" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "grant", "claude:a", "p", "issue_create", "--expires=a", "--expires=b" },
                        ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "revoke" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "revoke", "a", "b", "c", "d" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "grants", "a", "b" }, ErrorCode.TOO_MANY_ARGUMENTS),
                // ATA-008, ATA-022, ATA-031: the commands of the attachments; there is no option that removes files in the check
                Arguments.of(new String[] { "attachments-check", "--remove-orphan-files" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "attachments-check", "--purge-orphans=yes" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "attachments-check", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "attachments-rekey" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "attachments-rekey", "--from" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "attachments-rekey", "--from=a", "--to=b" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "attachments-key-create", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "attachments-key-create", "--active" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "attachments-prepare" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "attachments-prepare", "a", "b" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "attachments-prepare", "a", "--name" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "attachments-prepare", "a", "--bogus=1" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "attachments-send" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "attachments-send", "a", "b" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "attachments-send", "a" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "attachments-send", "a", "--upload-id=1", "--url" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "attachments-send", "a", "--upload-id=1", "--bogus=1" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "attachments-download" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "attachments-download", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "attachments-upload" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "attachments-upload", "plan", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "attachments-upload", "unknown" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "attachments-upload", "plan", "--staging=unexpected" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "attachments-upload", "send", "--operation-key=unexpected" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "driver-register" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "driver-register", "--jar=x" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "driver-register", "--jar=x", "--class=y", "extra" },
                        ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "mcp-check", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "mcp-check", "--url=ftp://host/mcp" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "mcp-check", "--url=https://user:password@host/mcp" },
                        ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "mcp-check", "--url=https://host/mcp?token=abc" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "oauth-client-add", "only-name" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "oauth-client-add", "name", "https://cb.example/oauth", "--auth-method=bogus" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "oauth-client-add", "name", "https://cb.example/oauth", "--unknown=1" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "oauth-client-list", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "oauth-client-revoke" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "oauth-client-revoke", "a", "b" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "oauth-grant-list", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "oauth-grant-list", "--client=" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "oauth-grant-list", "--client=  " }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "oauth-grant-list", "--author=x" }, ErrorCode.UNKNOWN_OPTION),
                Arguments.of(new String[] { "oauth-grant-revoke" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "oauth-grant-revoke", "a", "b" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "oauth-grant-revoke", "--all" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "oauth-grant-revoke", "--all", "fam-1", "--reason=emergency" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "oauth-grant-revoke", "fam-1", "--reason=emergency" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "oauth-key-retire" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "oauth-key-retire", "a", "b" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "oauth-setting", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "oauth-setting", "--state=BOGUS" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "oauth-setting", "--state" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "oauth-key-rotate", "extra" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "oauth-key-rotate", "--note" }, ErrorCode.MISSING_OPTION_VALUE),
                Arguments.of(new String[] { "tests-upload", "--ci" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "tests-upload", "--ci", "results.xml" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "tests-upload", "--ci", "results.xml", "--project=p1", "--milestone=1.0", "--milestone-id=m1" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "tests-upload", "--ci", "results.xml", "--project=p1", "--oidc-token-file=tok" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "tests-upload", "--ci", "results.xml", "--project=p1", "--url=http://remote.example/api" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "tests-upload", "--ci", "m1.ndjson", "m2.ndjson", "--project=p1", "--sync", "--operation-key=k" }, ErrorCode.TOO_MANY_ARGUMENTS),
                Arguments.of(new String[] { "tests-upload", "--ci", "results.xml", "--project=p1" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "tests-upload", "--ci", "results.xml", "--project=p1", "--operation-key=" + "k".repeat(129) }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "tests-scan", "src", "--ci", "--project=p1" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "rules-publish" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "rules-publish", "--set=S" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "rules-export" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "rules-export", "--project=p", "--out=x", "--lang=fr" },
                        ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "rules-import" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "rule-set" }, ErrorCode.MISSING_ARGUMENT),
                Arguments.of(new String[] { "rule-set", "bogus" }, ErrorCode.INVALID_OPTION_VALUE),
                Arguments.of(new String[] { "mcp-check", "--force" }, ErrorCode.UNKNOWN_OPTION));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9100")
    @ParameterizedTest(name = "{0} is {1}")
    @MethodSource("refusedCommandLines")
    @DisplayName("CLI-039 a wrong command line of the new commands is a usage error (exit 2) before any database or network work")
    void wrongCommandLinesAreUsageErrors(String[] line, ErrorCode expected, Cli cli, CapturedOutput captured) {
        RefusedStart refused = refusedInEnglish(cli, captured, line);

        assertThat(refused.outcome().exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(refused.outcome().code()).contains(expected);
        assertThat(refused.printed()).doesNotContain("password").doesNotContain("token=abc");
    }
}
