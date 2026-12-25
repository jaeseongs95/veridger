// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientCommand;
import org.veridger.cli.InstalledCli.Run;
import org.veridger.hookclient.ResidentAddress;

/** The commands of the client side with the built {@code ledger-cli.jar}, on a PC where no hook has started the resident program. */
@VeridgerKind("CLI")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ClientCommandProgramTest {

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
        first = cli.run(Map.of("JAVA_TOOL_OPTIONS", "-Djava.awt.headless=true"), "tests-convert", "junit.xml", "--out=결과.ndjson");
    }

    @AfterAll
    void endTheProgram() throws Exception {
        cli.endTheProgram();
    }

    @Test
    @DisplayName("ledger-cli.jar starts the resident program where none runs, and the program works in the folder of the command; the next command and the word start of the hook find the same program, because both jars carry the same build")
    void theJarStartsTheProgramOfTheHook() throws Exception {
        ResidentAddress started = cli.program();

        assertThat(first.exit()).as(first.toString()).isZero();
        assertThat(first.out()).hasSize(1);
        assertThat(cli.folder().resolve("결과.ndjson")).content().contains("SHOP-TC-UNIT-0001");
        Run second = cli.run(Map.of(), "attachments-prepare", "junit.xml");
        assertThat(second.exit()).isZero();
        assertThat(second.err()).isEmpty();
        assertThat(cli.hook("start").exit()).isZero();
        assertThat(cli.program()).isEqualTo(started);
    }

    @Test
    @DisplayName("a refused command says its reason and its usage in the language of the caller on the standard error and nothing else, and ends with the exit code of the refusal")
    void aRefusalIsTheReasonAndTheUsage() throws Exception {
        Run refused = cli.run(Map.of(), "attachments-prepare");

        assertThat(refused.exit()).isEqualTo(2);
        assertThat(refused.out()).isEmpty();
        assertThat(refused.err()).containsExactly(korean.getProperty("error.MISSING_ARGUMENT"), korean.getProperty("usage.header"),
                korean.getProperty(ClientCommand.ATTACHMENTS_PREPARE.usageKey()));
    }

    @Test
    @DisplayName("--debug has no effect on a command that the resident program runs, which the command says; the failure of the command follows, and neither the output nor the log of the program has a token of the call")
    void debugIsToldToHaveNoEffectAndTokensStayOutOfTheLog() throws Exception {
        Run failed = cli.run(Map.of("LEDGER_MCP_TOKEN", "mcp-token-of-the-call", "VERIDGER_CI_TOKEN", "ci-token-of-the-call"), "mcp-check",
                "--url=http://127.0.0.1:1/mcp", "--debug");

        assertThat(failed.exit()).isEqualTo(1);
        assertThat(failed.out()).isEmpty();
        assertThat(failed.err()).hasSize(3).first().isEqualTo(MessageFormat.format(korean.getProperty("option.no-effect"), "--debug"));
        assertThat(failed.err().get(1)).contains("exception chain (class names only");
        assertThat(failed.err()).last().isEqualTo(MessageFormat.format(korean.getProperty("error.MCP_UNREACHABLE"),
                "http://127.0.0.1:1/mcp"));
        assertThat(failed.err() + cli.logOfTheProgram()).doesNotContain("token-of-the-call");
    }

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
                command.destroyForcibly();
            }

            assertThat(server.tokenRequests()).singleElement().asString().contains("code=the-code");
            assertThat(command.exitValue()).as("the server is no MCP server").isEqualTo(1);
            assertThat(statusOf(browser, redirect, "code=the-code&state=" + state)).isEqualTo(401);
            assertThat(cli.logOfTheProgram()).doesNotContain(SignInServer.ACCESS_TOKEN, "the-code");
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
