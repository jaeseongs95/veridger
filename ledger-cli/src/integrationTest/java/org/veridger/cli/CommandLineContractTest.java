// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.MessageFormat;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ProgramExtension.Program;
import org.veridger.commandline.StreamCliOutput;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.ProgramStart;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.StoredSecrets;
import org.veridger.servertool.ServerToolApplication;
import org.veridger.servertool.support.PostgresDriverJar;
import org.veridger.testing.ChildEnvironment;
import org.veridger.testing.ChildJvm;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.TestDatabases;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a command line means, held by what goes in and what comes out alone: the words, the exit code, the standard output and the
 * standard error. Nothing here names a part of the parser or the runner, so the tests stay when those are replaced.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, ProgramExtension.class })
@ResourceLock(Resources.SYSTEM_PROPERTIES)
class CommandLineContractTest {

    private static final String SECRETS_HOME = "ledger.secrets.home";

    @TempDir
    Path tmp;

    private String homeBefore;

    /** A line that reaches the application reads no setting and no secret of the machine that runs the test, and speaks English. */
    @BeforeEach
    void aMachineWithoutAnInstallation() {
        homeBefore = System.getProperty(SECRETS_HOME);
        System.setProperty(SECRETS_HOME, tmp.resolve("no-installation").toString().replace('\\', '/'));
        LocaleContextHolder.setLocale(Locale.ENGLISH);
    }

    @AfterEach
    void forget() {
        if (homeBefore == null) {
            System.clearProperty(SECRETS_HOME);
        } else {
            System.setProperty(SECRETS_HOME, homeBefore);
        }
        LocaleContextHolder.resetLocaleContext();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH01")
    @Test
    @DisplayName("a command gets each value of its command line character for character: spaces, quotes, backslashes at the end, Korean, signs of a shell and of an option")
    void aCommandGetsTheValuesAsTheyWereGiven(Program program) throws IOException {
        Path file = Files.writeString(Files.createDirectories(tmp.resolve("Program Files (x86) 작업")).resolve("결과 one.txt"), "data");
        for (String name : List.of("two words", "  blanks around  ", "a \"quoted\" word", "'single' and `back`", "C:\\folder\\",
                "한글 이름 é", "a=b=--c", "--looks-like-an-option", "%PATH% $HOME & | ; < > ^ !", "@not-a-file", "tab\tand\nnewline")) {
            RecordingOutput output = new RecordingOutput();

            Outcome result = program.run(tmp.resolve("secrets"), output, "attachments-prepare", file.toString(), "--name=" + name);

            assertThat(result.exitCode()).as(name).isZero();
            assertThat(JsonMapper.shared().readTree(output.info()).get("fileName").asString()).isEqualTo(name);
        }
    }

    static Stream<Arguments> placesOfWordsAndOptions() {
        return Stream.of(
                Arguments.of(List.of("migrate", "-h"), 2, "error.TOO_MANY_ARGUMENTS"),
                Arguments.of(List.of("migrate", "--help=yes"), 2, "error.UNKNOWN_OPTION"),
                Arguments.of(List.of("grant", "claude:a", "p", "issue_create", "--note", "value"), 2, "error.MISSING_OPTION_VALUE"),
                Arguments.of(List.of("code-set", "G", "C", "n", "--inactive="), 2, "error.INVALID_OPTION_VALUE"),
                // after "--" a word is an argument, whatever it looks like
                Arguments.of(List.of("install-default", "--", "--x"), 2, "error.INVALID_OPTION_VALUE"),
                Arguments.of(List.of("code-set", "G", "C", "n", "--", "--sort"), 1, "error.DRIVER_NOT_CONFIGURED"),
                // an empty word is an argument too
                Arguments.of(List.of("project-add", "e2e", "E2E", ""), 1, "error.DRIVER_NOT_CONFIGURED"),
                // a Spring property before the command is not one of host-update, which reads none
                Arguments.of(List.of("--ledger.a=b", "host-update", "plan"), 2, "error.UNKNOWN_OPTION"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH02")
    @ParameterizedTest(name = "{0}")
    @MethodSource("placesOfWordsAndOptions")
    @DisplayName("the place and the form of a word decide what it is: an option value after a blank, a word after --, an empty word and an option before the command are refused or accepted with the same exit code and reason")
    void thePlaceOfAWordDecidesWhatItIs(List<String> line, int exit, String reason, CapturedOutput captured) {
        // started the way the main method starts it, with the exit code that Boot gives the process
        Outcome result = ProgramStart.run(new SpringApplication(ServerToolApplication.class), null, _ -> {
        }, List.of(), line.toArray(String[]::new));

        assertThat(result.exitCode()).isEqualTo(exit);
        // the texts have no argument, so the bundle holds them as they are printed
        assertThat(captured.getAll()).contains(Bundles.ENGLISH.load().getProperty(reason));
    }

    static Stream<List<String>> acceptedPlaces() {
        return Stream.of(List.of("--ledger.secrets.instance=other", "install-default", "instance-name"),
                List.of("install-default", "--", "instance-name"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH03")
    @ParameterizedTest(name = "{0}")
    @MethodSource("acceptedPlaces")
    @DisplayName("a Spring property before the command and the end of the options before the argument change nothing: the answer is the one line of the command on the standard output")
    void aPropertyBeforeTheCommandAndTheEndOfOptionsAreAccepted(List<String> line, CapturedOutput captured) {
        assertThat(LedgerCliApplication.run(line.toArray(String[]::new), new StreamCliOutput())).isZero();

        assertThat(captured.getOut().lines()).containsExactly("veridger");
        assertThat(captured.getErr()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH04")
    @ParameterizedTest
    @ValueSource(strings = { "tests", "host", "clear", "quit", "script", "@lines.txt" })
    @DisplayName("a word that only begins a command, that a shell would know itself or that names a file of lines is no command: exit 2, the list of every command on the standard error, nothing on the standard output")
    void aWordThatIsNoCommandStaysOne(String word, CapturedOutput captured) throws IOException {
        Path lines = Files.writeString(tmp.resolve("lines.txt"), "install-default instance-name\n");
        String first = word.startsWith("@") ? "@" + lines : word;
        Properties english = Bundles.ENGLISH.load();

        assertThat(LedgerCliApplication.run(new String[] { first }, new StreamCliOutput())).isEqualTo(2);

        assertThat(captured.getOut()).isEmpty();
        assertThat(captured.getErr().lines()).startsWith(english.getProperty("error.UNKNOWN_COMMAND"),
                english.getProperty("usage.header"), english.getProperty("usage.secret-set"))
                .contains(english.getProperty("usage.tests-convert"), english.getProperty("usage.host-update"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWH05")
    @Test
    @DisplayName("ledger-cli.jar ends with exit code 3 for a step that only the operator can do: a ledger schema that the account may not use; the account and the schema are named on the standard error and the standard output is empty")
    void theOperatorStepIsExitCodeThree() throws IOException, InterruptedException, NoSuchAlgorithmException {
        try (ClonedDatabase database = TestDatabases.shared().newDatabase()) {
            // nothing has let the account of the application into the schema of the copy
            String account = TestDatabases.shared().settings().appUser();
            StoredSecrets.store(tmp.resolve("secrets"), "common", "ledger.jdbc.password",
                    TestDatabases.shared().settings().appPassword().orElseThrow());
            Path driver = PostgresDriverJar.path();
            Path out = tmp.resolve("out.txt");
            Path err = tmp.resolve("err.txt");
            ProcessBuilder command = new ProcessBuilder(Stream.concat(
                    Stream.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()),
                    Stream.concat(ChildJvm.coverageAgent().stream(), Stream.of("-Duser.language=en", "-Duser.country=",
                            "-jar", System.getProperty("ledger.test.cli-jar"), "grants",
                            "--ledger.secrets.home=" + tmp.toString().replace(File.separatorChar, '/'),
                            "--ledger.jdbc.url=" + database.url(), "--ledger.jdbc.username=" + account,
                            "--ledger.jdbc.driver.jar=" + driver, "--ledger.jdbc.driver.class-name=" + PostgresDriverJar.DRIVER_CLASS,
                            "--ledger.jdbc.driver.sha256="
                                    + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(driver))))))
                    .toList());
            ChildEnvironment.remove(command.environment(), ChildEnvironment.JVM_OPTION_VARIABLES);

            Process process = command.redirectOutput(out.toFile()).redirectError(err.toFile()).start();

            assertThat(process.waitFor(120, TimeUnit.SECONDS)).as("the JVM ends").isTrue();
            String report = Files.readString(err, StandardCharsets.UTF_8);
            assertThat(process.exitValue()).as(report).isEqualTo(3);
            assertThat(Files.readString(out, StandardCharsets.UTF_8)).isEmpty();
            assertThat(report).contains(new MessageFormat(Bundles.ENGLISH.load().getProperty("error.SCHEMA_NOT_USABLE"))
                    .format(new Object[] { account, TestDatabases.SCHEMA }));
        }
    }
}
