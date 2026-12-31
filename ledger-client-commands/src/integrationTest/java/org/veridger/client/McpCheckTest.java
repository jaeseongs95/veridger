// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.support.CliExtension;
import org.veridger.client.support.CliExtension.Cli;
import org.veridger.client.support.McpTestServer;
import org.veridger.commandline.ExitStatus;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.testing.EnglishMessages;
import org.veridger.commandline.testing.OpenCli;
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
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class McpCheckTest {

    private static final String TOKEN = "Bearer-Token-0123456789-unique-value";
    private static final String OTHER_TOKEN = "Wrong-Token-9876543210-unique-value";
    /** How many tools the contract names: 22 write/signed tools (with ledger_whoami, ledger_rule_drafts, and ledger_test_case_save), 5 attachment, 1 download, 20 read. */
    private static final int CONTRACT_SIZE = 48;

    /** The port that the seed of this installation names for its MCP server. */
    private volatile int installedPort;
    /** The program of an installation whose secret store holds the token: the runner refuses it as an option. */
    private final OpenCli withToken;

    McpCheckTest(@TempDir Path secrets) {
        StoredSecrets.store(secrets, "mcp", "ledger.mcp.token", TOKEN);
        InstallDefaults defaults = new InstallDefaults(new PackagedSeed()) {
            @Override
            public int mcpPort() {
                return installedPort;
            }
        };
        withToken = new Cli().withBeans(context -> context.registerBean("testInstallDefaults", InstallDefaults.class,
                () -> defaults, definition -> definition.setPrimary(true))).open(secrets);
    }

    @AfterAll
    void endWithToken() {
        withToken.close();
    }

    @AfterEach
    void forgetTheInstalledPort() {
        installedPort = 0;
    }

    private McpTestServer server(List<String> tools) {
        return McpTestServer.start(TOKEN, tools);
    }

    private static void assertNoSecret(CapturedOutput captured, RecordingOutput output) {
        assertThat(captured.getAll()).doesNotContain(TOKEN).doesNotContain(OTHER_TOKEN);
        assertThat(output.info() + output.warnings()).doesNotContain(TOKEN, OTHER_TOKEN);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8999")
    @Test
    @DisplayName("CLI-010 mcp-check connects with the MCP Java SDK client and the bearer token, lists the tools and verifies every expected name: exit 0, the output prints how many the server lists, which may be more than expected")
    void checksARunningServer(CapturedOutput captured) {
        List<String> tools = new ArrayList<>(ToolContract.all());
        tools.add("ledger_future_tool");
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(tools)) {
            Outcome result = withToken.run(output, "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isZero();
            assertThat(result.failure()).isNull();
            assertThat(output.info()).contains((CONTRACT_SIZE + 1) + " tools listed")
                    .contains("all " + CONTRACT_SIZE + " expected tools").contains(server.url());
        }
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9000")
    @Test
    @DisplayName("CLI-010 the list the command expects is the 48 names of the contract")
    void theExpectedListIsTheContract() {
        assertThat(ToolContract.all()).hasSize(CONTRACT_SIZE).doesNotHaveDuplicates();
        assertThat(ToolContract.WRITE).hasSize(22);
        assertThat(ToolContract.ATTACHMENT).containsExactly("artifact_begin", "artifact_chunk", "artifact_finish",
                "artifact_status", "artifact_read");
        assertThat(ToolContract.DOWNLOAD).containsExactly("artifact_download_chunk");
        assertThat(ToolContract.READ).hasSize(20);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9004")
    @Test
    @DisplayName("CLI-040 the bearer token comes from the secret store (the setting ledger.mcp.token, read as a configtree "
            + "file); without --url the command checks the local server, the loopback address with the MCP port of the "
            + "installation")
    void theTokenOfTheStoreGoesToTheLocalServer(CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(ToolContract.all())) {
            installedPort = URI.create(server.url()).getPort();

            Outcome result = withToken.run(output, "mcp-check");

            assertThat(result.exitCode()).isZero();
            assertThat(output.info()).contains(CONTRACT_SIZE + " tools listed").contains(server.url());
        }
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9005")
    @Test
    @DisplayName("CLI-040 without any token the command is MCP_TOKEN_MISSING (exit 1) and says how to store it; nothing is sent")
    void missingToken(OpenCli program) {
        try (McpTestServer server = server(ToolContract.all())) {
            Outcome result = program.run(new RecordingOutput(), "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ClientErrorCode.MCP_TOKEN_MISSING);
            assertThat(program.report(result)).contains("secret-set ledger.mcp.token");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9006")
    @Test
    @DisplayName("CLI-011 a tool of the contract is missing on the server: MCP_TOOL_MISSING (exit 1) naming it, without the token")
    void missingTool(CapturedOutput captured) {
        List<String> tools = new ArrayList<>(ToolContract.all());
        tools.remove("ledger_stats");
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = server(tools)) {
            Outcome result = withToken.run(output, "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ClientErrorCode.MCP_TOOL_MISSING);
            assertThat(result.refusal().orElseThrow().arguments().get(1)).isEqualTo("ledger_stats");
            assertThat(withToken.report(result)).contains("ledger_stats").doesNotContain(TOKEN);
        }
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9007")
    @Test
    @DisplayName("CLI-011 a wrong bearer token is refused by the server: MCP_AUTHORIZATION_REFUSED (exit 1), and neither the wrong nor the right token is printed")
    void wrongBearer(CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();
        try (McpTestServer server = McpTestServer.start(OTHER_TOKEN, ToolContract.all())) {
            Outcome result = withToken.run(output, "mcp-check", "--url=" + server.url());

            assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
            assertThat(result.code()).contains(ClientErrorCode.MCP_AUTHORIZATION_REFUSED);
            assertThat(withToken.report(result)).doesNotContain(TOKEN);
            assertThat(output.warnings()).singleElement().asString().contains("the MCP check of", "exception chain", "Exception");
        }
        assertNoSecret(captured, output);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9008")
    @Test
    @DisplayName("CLI-011 an URL where nothing listens: MCP_UNREACHABLE (exit 1) naming the URL, without the token")
    void unreachable(CapturedOutput captured) {
        RecordingOutput output = new RecordingOutput();
        String url;
        try (McpTestServer server = server(ToolContract.all())) {
            url = server.url();
        }

        Outcome result = withToken.run(output, "mcp-check", "--url=" + url);

        assertThat(result.exitCode()).isEqualTo(ExitStatus.FAILURE.code());
        assertThat(result.code()).contains(ClientErrorCode.MCP_UNREACHABLE);
        assertThat(output.warnings()).singleElement().asString().contains("exception chain", "Exception");
        assertThat(withToken.report(result)).contains(url).doesNotContain(TOKEN);
        assertNoSecret(captured, output);
    }

}
