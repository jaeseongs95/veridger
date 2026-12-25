// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.support.GenericApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.support.CliExtension;
import org.veridger.client.support.CliExtension.Cli;
import org.veridger.client.support.McpTestServer;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.Outcome;
import org.veridger.commandline.testing.RecordingOutput;
import org.veridger.commandline.testing.StoredSecrets;
import org.veridger.domain.rule.ToolContract;

/**
 * CLI-010, CLI-011 and CLI-040: {@code mcp-check} against a real MCP server started in the test (the MCP Java SDK server over
 * Streamable HTTP in an embedded Tomcat, see {@link McpTestServer}), with the application context of the CLI and no database:
 * the command needs none, so the test opens no test database. Which tools the expected list holds is the business of
 * {@link ToolContract}, which the catalogue tests of the MCP server module compare with the tools of the product server.
 */
@VeridgerKind("INT")
@ExtendWith({ OutputCaptureExtension.class, CliExtension.class, EnglishMessages.class })
class McpCheckTest {

    private static final String TOKEN = "Bearer-Token-0123456789-unique-value";
    private static final String WRONG_TOKEN = "Wrong-Token-9876543210-unique-value";
    /** How many tools the contract names: 23 write/signed tools (with ledger_whoami, ledger_rule_drafts, and ledger_test_case_save), 5 attachment, 1 download, 21 read. */
    private static final int CONTRACT_SIZE = 50;

    @TempDir
    Path tmp;

    private Outcome run(Cli cli, RecordingOutput output, String... args) {
        return cli.run(tmp.resolve("secrets"), output, args);
    }

    /** The token comes from the secret store (the folder mcp of the secret directory): the runner refuses it as an option. */
    private Cli withToken(Cli cli, String token) {
        StoredSecrets.store(tmp.resolve("secrets"), "mcp", "ledger.mcp.token", token);
        return cli;
    }

    private McpTestServer server(List<String> tools) {
        try {
            return McpTestServer.start(Files.createDirectories(tmp.resolve("tomcat")), TOKEN, tools);
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** The defaults of an installation whose MCP server listens on this port and not on the one of the seed. */
    private static Consumer<GenericApplicationContext> installedOn(int port) {
        InstallDefaults defaults = new InstallDefaults(new PackagedSeed()) {
            @Override
            public int mcpPort() {
                return port;
            }
        };
        return context -> context.registerBean("testInstallDefaults", InstallDefaults.class, () -> defaults,
                definition -> definition.setPrimary(true));
    }

    private static void assertNoSecret(CapturedOutput captured, RecordingOutput output) {
        assertThat(captured.getAll()).doesNotContain(TOKEN).doesNotContain(WRONG_TOKEN);
        assertThat(output.info()).doesNotContain(TOKEN).doesNotContain(WRONG_TOKEN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8999")
    @Test
    @DisplayName("CLI-010 mcp-check connects with the MCP Java SDK client and the bearer token, lists the tools and verifies every expected name: exit 0, the output prints the count")
    void checksARunningServer(Cli cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(ToolContract.all())) {
            Outcome result = run(withToken(cli, TOKEN), output, "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isZero();
            assertThat(result.failure()).isNull();
            assertThat(output.info()).contains(CONTRACT_SIZE + " tools listed")
                    .contains("all " + CONTRACT_SIZE + " expected tools").contains(server.url());
        }
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9000")
    @Test
    @DisplayName("CLI-010 the list the command expects is the 50 names of the contract")
    void theExpectedListIsTheContract() {
        assertThat(ToolContract.all()).hasSize(CONTRACT_SIZE).doesNotHaveDuplicates();
        assertThat(ToolContract.WRITE).hasSize(23);
        assertThat(ToolContract.ATTACHMENT).containsExactly("artifact_begin", "artifact_chunk", "artifact_finish",
                "artifact_status", "artifact_read");
        assertThat(ToolContract.DOWNLOAD).containsExactly("artifact_download_chunk");
        assertThat(ToolContract.READ).hasSize(21);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9001")
    @Test
    @DisplayName("CLI-010 a server that lists more tools than expected is accepted; the count is the number it lists")
    void extraToolsAreAccepted(Cli cli) {
        List<String> tools = new ArrayList<>(ToolContract.all());
        tools.add("ledger_future_tool");
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(tools)) {
            Outcome result = run(withToken(cli, TOKEN), output, "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isZero();
            assertThat(output.info()).contains((CONTRACT_SIZE + 1) + " tools listed")
                    .contains("all " + CONTRACT_SIZE + " expected tools");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9002")
    @Test
    @DisplayName("CLI-010 a portal-added common prefix is resolved for the complete contract")
    void portalNamespaceIsAccepted(Cli cli) {
        List<String> tools = ToolContract.all().stream().map(name -> "ledger_" + name).toList();
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(tools)) {
            Outcome result = run(withToken(cli, TOKEN), output,
                    "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isZero();
            assertThat(output.info()).contains(CONTRACT_SIZE + " tools listed")
                    .contains("all " + CONTRACT_SIZE + " expected tools");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9003")
    @Test
    @DisplayName("CLI-010 two complete portal namespaces are refused rather than mixed or chosen arbitrarily")
    void ambiguousPortalNamespacesAreRefused(Cli cli) {
        List<String> tools = ToolContract.all().stream()
                .flatMap(name -> java.util.stream.Stream.of("ledger_" + name, "other_" + name)).toList();
        Outcome result;
        try (McpTestServer server = server(tools)) {
            result = run(withToken(cli, TOKEN), new RecordingOutput(),
                    "mcp-check", "--url=" + server.url());
        }
        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ClientErrorCode.MCP_TOOL_AMBIGUOUS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9004")
    @Test
    @DisplayName("CLI-040 the bearer token comes from the secret store (the setting ledger.mcp.token, read as a configtree "
            + "file); without --url the command checks the local server, the loopback address with the MCP port of the "
            + "installation")
    void theTokenOfTheStoreGoesToTheLocalServer(Cli cli, CapturedOutput captured) throws IOException {
        // the folder of the token of the agents (SecretFolder.MCP), a configuration tree of its own that the CLI imports
        Path secrets = Files.createDirectories(tmp.resolve("secrets").resolve("mcp"));
        Files.writeString(secrets.resolve("ledger.mcp.token"), TOKEN);
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(ToolContract.all())) {
            Outcome result = run(cli.withBeans(installedOn(URI.create(server.url()).getPort())), output, "mcp-check");

            assertThat(result.exitCode()).isZero();
            assertThat(output.info()).contains(CONTRACT_SIZE + " tools listed").contains(server.url());
        }
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9005")
    @Test
    @DisplayName("CLI-040 without any token the command is MCP_TOKEN_MISSING (exit 1) and says how to store it; nothing is sent")
    void missingToken(Cli cli, CapturedOutput captured) {
        try (McpTestServer server = server(ToolContract.all())) {
            Outcome result = run(cli, new RecordingOutput(), "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ClientErrorCode.MCP_TOKEN_MISSING);
            assertThat(captured.getAll()).contains("secret-set ledger.mcp.token");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9006")
    @Test
    @DisplayName("CLI-011 a tool of the contract is missing on the server: MCP_TOOL_MISSING (exit 1) naming it, without the token")
    void missingTool(Cli cli, CapturedOutput captured) {
        List<String> tools = new ArrayList<>(ToolContract.all());
        tools.remove("ledger_stats");
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(tools)) {
            Outcome result = run(withToken(cli, TOKEN), output, "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ClientErrorCode.MCP_TOOL_MISSING);
            assertThat(result.refusal().orElseThrow().arguments().get(1)).isEqualTo("ledger_stats");
            assertThat(captured.getAll()).contains("ledger_stats");
        }
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9007")
    @Test
    @DisplayName("CLI-011 a wrong bearer token is refused by the server: MCP_AUTHORIZATION_REFUSED (exit 1), and neither the wrong nor the right token is printed")
    void wrongBearer(Cli cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(ToolContract.all())) {
            Outcome result = run(withToken(cli, WRONG_TOKEN), output, "mcp-check",
                    "--url=" + server.url());

            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ClientErrorCode.MCP_AUTHORIZATION_REFUSED);
            assertThat(captured.getAll()).contains("the MCP check of").contains("exception chain").contains("Exception");
        }
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9008")
    @Test
    @DisplayName("CLI-011 an URL where nothing listens: MCP_UNREACHABLE (exit 1) naming the URL, without the token")
    void unreachable(Cli cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();
        String url;
        try (McpTestServer server = server(ToolContract.all())) {
            url = server.url();
        }

        Outcome result = run(withToken(cli, TOKEN), output, "mcp-check", "--url=" + url);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ClientErrorCode.MCP_UNREACHABLE);
        assertThat(captured.getAll()).contains("exception chain").contains("Exception");
        assertThat(captured.getAll()).contains(url);
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9009")
    @Test
    @DisplayName("CLI-040 a URL that is not http or https is a usage error (exit 2) before any connection is made, and the token is not printed")
    void aBadUrlNeverReachesTheNetwork(Cli cli, CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();

        Outcome result = run(withToken(cli, TOKEN), output, "mcp-check",
                "--url=file:///etc/passwd");

        assertThat(result.exitCode()).isEqualTo(ExitStatus.USAGE.code());
        assertThat(result.code()).contains(ErrorCode.INVALID_OPTION_VALUE);
        assertNoSecret(captured, output);
    }
}
