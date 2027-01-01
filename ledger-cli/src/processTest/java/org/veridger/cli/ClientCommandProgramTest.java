// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.PrivateServer.RefusingProxy;
import org.veridger.client.ClientCommand;
import org.veridger.cli.InstalledCli.Run;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.testing.ChildProcesses;
import tools.jackson.databind.json.JsonMapper;

/** The commands of the client side with the built {@code ledger-cli.jar}, on a PC where no hook has started the resident program. */
@VeridgerKind("CLI")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClientCommandProgramTest {

    /**
     * A name beyond ASCII that a command line of this machine can hold: on Windows the start program of Java takes its arguments in
     * the code page of the system.
     */
    private static final String RESULT = Stream.of("결과.ndjson", "résultat.ndjson")
            .filter(Charset.forName(System.getProperty("sun.jnu.encoding")).newEncoder()::canEncode).findFirst().orElseThrow();

    private final InstalledCli cli;
    private final Properties korean = Bundles.KOREAN.load();
    private final Run first;

    ClientCommandProgramTest(@TempDir Path directory) throws Exception {
        cli = InstalledCli.in(directory);
        Files.writeString(cli.folder().resolve("junit.xml"), """
                <testsuite name="t"><testcase name="a" classname="T"><properties>
                <property name="veridger.case_id" value="SHOP-TC-UNIT-0001"/></properties></testcase></testsuite>
                """);
        // the program inherits the option, so a sign-in of the test opens no browser on the desktop of the person who runs it
        first = cli.run(Map.of("JAVA_TOOL_OPTIONS", "-Djava.awt.headless=true"), "tests-convert", "junit.xml", "--out=" + RESULT);
    }

    @AfterAll
    void endTheProgram() throws Exception {
        cli.endTheProgram();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1632")
    @Test
    @DisplayName("ledger-cli.jar starts the resident program where none runs, and the program works in the folder of the command; the next command and the word start of the hook find the same program, because both jars carry the same build")
    void theJarStartsTheProgramOfTheHook() throws Exception {
        ResidentAddress started = cli.program();

        assertThat(first.exit()).as(first.toString()).isZero();
        assertThat(first.out()).singleElement().asString().contains(RESULT);
        assertThat(cli.folder().resolve(RESULT)).content().contains("SHOP-TC-UNIT-0001");
        Run second = cli.run(Map.of(), "attachments-prepare", "junit.xml");
        assertThat(second.exit()).isZero();
        assertThat(second.err()).isEmpty();
        assertThat(cli.hook("start").exit()).isZero();
        assertThat(cli.program()).isEqualTo(started);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1633")
    @Test
    @DisplayName("a refused command says its reason and its usage in the language of the caller on the standard error and nothing else, and ends with the exit code of the refusal")
    void aRefusalIsTheReasonAndTheUsage() throws Exception {
        Run refused = cli.run(Map.of(), "attachments-prepare");

        assertThat(refused.exit()).isEqualTo(2);
        assertThat(refused.out()).isEmpty();
        assertThat(refused.err()).containsExactly(korean.getProperty("error.MISSING_ARGUMENT"), korean.getProperty("usage.header"),
                korean.getProperty(ClientCommand.ATTACHMENTS_PREPARE.usageKey()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1688")
    @ParameterizedTest
    @CsvSource({"--ledger.mcp.token=a-secret, ledger.mcp.token", "--CI_TOKEN=a-secret, ci-token",
            "--url=JDBC:postgresql://host/db?password=a-secret, url"})
    @DisplayName("a secret on the command line of a client command is refused with the usage of every command of ledger-cli, in its order, and is not repeated")
    void aSecretIsRefusedWithEveryCommand(String option, String named) throws Exception {
        Run refused = cli.run(Map.of(), "attachments-prepare", "junit.xml", option);

        assertThat(refused.exit()).isEqualTo(2);
        assertThat(refused.out()).isEmpty();
        assertThat(String.join("\n", refused.err())).isEqualTo(
                MessageFormat.format(korean.getProperty("error.SECRET_ON_COMMAND_LINE"), named) + "\n" + usageOfEveryCommand())
                .doesNotContain("a-secret");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-NEWC03")
    @Test
    @DisplayName("after -- every word is an operand: a file named --help is measured, and a line whose first operand is no command is refused with every command of ledger-cli")
    void aWordAfterTheEndOfTheOptionsIsAnOperand(@TempDir Path folder) throws Exception {
        Files.writeString(folder.resolve("--help"), "data");
        InstalledCli there = new InstalledCli(cli.home(), cli.keys(), folder);

        Run prepared = there.run(Map.of(), "attachments-prepare", "--", "--help");
        Run refused = there.run(Map.of(), "--", "--unknown", "attachments-prepare", "a.txt");

        assertThat(prepared.exit()).as(prepared.toString()).isZero();
        assertThat(JsonMapper.shared().readTree(String.join("\n", prepared.out())).get("fileName").asString()).isEqualTo("--help");
        assertThat(refused.exit()).isEqualTo(2);
        assertThat(refused.out()).isEmpty();
        assertThat(String.join("\n", refused.err()))
                .isEqualTo(korean.getProperty("error.UNKNOWN_COMMAND") + "\n" + usageOfEveryCommand());
    }

    /** The usage text that lists every command of ledger-cli. */
    private String usageOfEveryCommand() {
        return Stream.concat(Stream.of("usage.header"), Stream.of(CliCommand.values()).map(CliCommand::usageKey))
                .map(korean::getProperty).collect(Collectors.joining("\n"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1689")
    @ParameterizedTest
    @CsvSource({"team.properties, SPRING_CONFIG_LOCATION", "application.properties, NOTHING", "config/application.yaml, NOTHING",
            "config/team/application.properties, NOTHING"})
    @DisplayName("a settings file that a variable of the caller names, or that is in the folder of the call, is read, and its placeholders find every variable of the caller")
    void aSettingsFileOfTheCaller(String file, String naming, @TempDir Path folder) throws Exception {
        Path settings = folder.resolve(file);
        Files.createDirectories(settings.getParent());
        Files.writeString(settings, "spring.config.import" + (file.endsWith("yaml") ? ": " : "=") + "${SETTINGS_OF_THE_TEAM}\n");

        Run refused = new InstalledCli(cli.home(), cli.keys(), folder).run(
                Map.of(naming, file, "SETTINGS_OF_THE_TEAM", "absent.properties"), "attachments-prepare", "junit.xml");

        assertThat(refused.exit()).isEqualTo(1);
        assertThat(refused.out()).isEmpty();
        assertThat(refused.err()).singleElement().asString().contains("absent.properties");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1634")
    @Test
    @DisplayName("--debug has no effect on a command that the resident program runs, which the command says; the failure of the command follows, and neither the output nor the log of the program has a token of the call")
    void debugIsToldToHaveNoEffectAndTokensStayOutOfTheLog() throws Exception {
        Run failed = cli.run(Map.of("LEDGER_MCP_TOKEN", "mcp-token-of-the-call", "VERIDGER_CI_TOKEN", "ci-token-of-the-call"), "mcp-check",
                "--url=http://127.0.0.1:1/mcp", "--debug");

        assertThat(failed.exit()).isEqualTo(1);
        assertThat(failed.out()).isEmpty();
        assertThat(failed.err()).hasSize(3).first().isEqualTo(MessageFormat.format(korean.getProperty("option.no-effect"), "--debug"));
        assertThat(failed.err().get(1)).startsWith(MessageFormat.format(korean.getProperty("mcp-check.warn.failed"),
                "http://127.0.0.1:1/mcp", "")).contains("Exception");
        assertThat(failed.err()).last().isEqualTo(MessageFormat.format(korean.getProperty("error.MCP_UNREACHABLE"),
                "http://127.0.0.1:1/mcp"));
        assertThat(failed.err() + cli.logOfTheProgram()).doesNotContain("token-of-the-call");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1635")
    @Test
    @DisplayName("mcp-check --oauth prints the address of the sign-in while it waits; the browser comes back to the resident program, which takes the redirect of this sign-in only, and the address is closed again when the sign-in has ended")
    void aSignInComesBackToTheResidentProgram() throws Exception {
        try (SignInServer server = new SignInServer(); HttpClient browser = HttpClient.newHttpClient()) {
            Process command = cli.builder(Map.of(), "mcp-check", "--oauth", "--url=" + server.address())
                    .redirectError(cli.home().resolve("sign-in.txt").toFile()).start();
            URI redirect;
            String state;
            try (BufferedReader out = command.inputReader(StandardCharsets.UTF_8)) {
                String line = out.readLine();
                assertThat(line).as("the command says it at once: it goes on when the browser has come back").contains("/authorize?");
                redirect = URI.create(parameter(line, "redirect_uri"));
                state = parameter(line, "state");

                assertThat(redirect.getPort()).isEqualTo(cli.program().port());
                assertThat(statusOf(browser, redirect, "code=the-code&state=another")).isEqualTo(400);
                assertThat(statusOf(browser, redirect, "code=the-code&state=" + state)).isEqualTo(200);
                assertThat(command.waitFor(120, TimeUnit.SECONDS)).as("the command ends").isTrue();
            } finally {
                ChildProcesses.endIfRunning(command);
            }

            assertThat(server.tokenRequests()).singleElement().asString().contains("code=the-code");
            assertThat(command.exitValue()).as("the server is no MCP server").isEqualTo(1);
            assertThat(statusOf(browser, redirect, "code=the-code&state=" + state)).isEqualTo(401);
            assertThat(cli.logOfTheProgram()).doesNotContain(SignInServer.ACCESS_TOKEN, "the-code");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1639")
    @Test
    @DisplayName("the trust store and the proxy that are given to the Java of ledger-cli hold for that command: it reaches a server with a private certificate and goes through the proxy; the next command without them ends as before, and the log of the program has no password of the store")
    void theTrustStoreAndTheProxyAreThoseOfTheCommand() throws Exception {
        try (PrivateServer server = new PrivateServer(cli.folder().resolve("private.p12")); RefusingProxy proxy = new RefusingProxy()) {
            Files.writeString(cli.folder().resolve("staging.json"), """
                    {"ingest_id":"0f5f1d3a-7a64-4a7e-9d53-2f0f6a3f7c11","size":1,"sha256":"%s","ticket":"ticket.signature"}
                    """.formatted("0".repeat(64)));
            String address = "https://" + server.authority();
            String trust = "-Djavax.net.ssl.trustStore=private.p12 -Djavax.net.ssl.trustStorePassword=" + PrivateServer.PASSWORD;
            for (List<String> line : List.of(List.of("tests-status", "--staging=staging.json", "--url=" + address),
                    List.of("mcp-check", "--url=" + address + "/mcp"), List.of("mcp-check", "--oauth", "--url=" + address + "/mcp"))) {
                String[] words = line.toArray(String[]::new);

                Run trusting = cli.run(Map.of("JAVA_TOOL_OPTIONS", trust, "LEDGER_MCP_TOKEN", "a-token"), words);
                assertThat(server.newPaths()).as("%s: %s", line, trusting.err()).isNotEmpty();
                Run after = cli.run(Map.of("LEDGER_MCP_TOKEN", "a-token"), words);
                assertThat(after.exit()).isEqualTo(1);
                assertThat(server.newPaths()).as("%s: %s", line, after.err()).isEmpty();
            }

            Run unknown = cli.run(Map.of(), "tests-status", "--staging=staging.json", "--url=" + address);
            assertThat(unknown.err()).containsExactly(MessageFormat.format(korean.getProperty("error.ATTACHMENTS_TRANSFER_FAILED"),
                    address, "SSLHandshakeException"));
            cli.run(Map.of("JAVA_TOOL_OPTIONS", "-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=" + proxy.port()
                    + " -Dhttp.nonProxyHosts="), "tests-status", "--staging=staging.json", "--url=" + address);
            assertThat(proxy.asked()).isEqualTo("CONNECT " + server.authority() + " HTTP/1.1");
            assertThat(cli.logOfTheProgram()).doesNotContain(PrivateServer.PASSWORD);
        }
    }

    /** A parameter of the address in the line, decoded. */
    private static String parameter(String line, String name) {
        return Pattern.compile("[?&]" + name + "=([^&\\s]+)").matcher(line).results().findFirst()
                .map(found -> URLDecoder.decode(found.group(1), StandardCharsets.UTF_8)).orElseThrow();
    }

    private static int statusOf(HttpClient browser, URI redirect, String query) throws Exception {
        return browser.send(HttpRequest.newBuilder(URI.create(redirect + "?" + query)).timeout(Duration.ofSeconds(30)).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode();
    }
}
