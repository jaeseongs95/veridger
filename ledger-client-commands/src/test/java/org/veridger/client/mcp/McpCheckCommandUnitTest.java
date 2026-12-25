// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.UnresolvedAddressException;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.attestation.ProductVersion;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.CliMessages;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.UsageException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests for {@link McpCheckCommand} and {@link McpCheckProperties} covering URL validation, token redaction,
 * and exception-chain translation without leaking bearer tokens.
 */
@VeridgerKind("UNIT")
class McpCheckCommandUnitTest {

    private static McpCheckCommand command(@Nullable String token, List<String> lines) {
        return new McpCheckCommand(new McpCheckProperties(token), new InstallDefaults(new PackagedSeed()),
                JsonMapper.builder().build(), lines::add, mock(CliMessages.class), mock(OAuthAccessTokenProvider.class));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6346")
    @Test
    @DisplayName("MCHK-01 McpCheckProperties hides token in toString and command validates metadata, operands, and token")
    void propertiesRedactionAndBasicValidation() {
        McpCheckProperties props = new McpCheckProperties("super-secret-bearer-token");
        assertThat(props.toString()).doesNotContain("super-secret-bearer-token").contains("hidden");

        List<String> lines = new ArrayList<>();
        McpCheckCommand missingToken = command("   ", lines);
        assertThat(missingToken.name()).isEqualTo(ClientCommand.MCP_CHECK);
        assertThat(missingToken.options()).containsExactlyInAnyOrder("url", "oauth");

        assertThatThrownBy(() -> missingToken.run(List.of("extra"), new DefaultApplicationArguments()))
                .isInstanceOfSatisfying(UsageException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.TOO_MANY_ARGUMENTS));
        assertThatThrownBy(() -> missingToken.run(List.of(), new DefaultApplicationArguments()))
                .isInstanceOfSatisfying(FailureException.class,
                        e -> assertThat(e.code()).isEqualTo(ClientErrorCode.MCP_TOKEN_MISSING));
        assertThatThrownBy(missingToken::requireToken)
                .isInstanceOfSatisfying(FailureException.class,
                        e -> assertThat(e.code()).isEqualTo(ClientErrorCode.MCP_TOKEN_MISSING));
        assertThatThrownBy(() -> command(null, lines).requireToken())
                .isInstanceOfSatisfying(FailureException.class,
                        e -> assertThat(e.code()).isEqualTo(ClientErrorCode.MCP_TOKEN_MISSING));

        McpCheckCommand valid = command("valid-token", lines);
        assertThat(valid.requireToken()).isEqualTo("valid-token");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6347")
    @Test
    @DisplayName("MCHK-02 resolveEndpoint and shown validate schemes, hosts, secrets in URI, and default /mcp path")
    void endpointValidationAndFormatting() {
        McpCheckCommand cmd = command("tok", new ArrayList<>());

        URI defaultUri = cmd.resolveEndpoint(null);
        assertThat(defaultUri.getScheme()).isEqualTo("http");
        assertThat(cmd.shown(defaultUri)).endsWith("/mcp");

        URI httpsRoot = cmd.resolveEndpoint("https://example.test/");
        assertThat(cmd.shown(httpsRoot)).isEqualTo("https://example.test/mcp");
        URI httpsNoPath = cmd.resolveEndpoint("https://example.test");
        assertThat(cmd.shown(httpsNoPath)).isEqualTo("https://example.test/mcp");
        URI customPath = cmd.resolveEndpoint("http://127.0.0.1:9999/custom");
        assertThat(cmd.shown(customPath)).isEqualTo("http://127.0.0.1:9999/custom");

        assertThatThrownBy(() -> cmd.resolveEndpoint("://not-a-uri"))
                .isInstanceOfSatisfying(UsageException.class, e -> {
                    assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE);
                    assertThat(e.getCause()).isInstanceOf(IllegalArgumentException.class)
                            .hasCauseInstanceOf(java.net.URISyntaxException.class);
                });

        for (String bad : List.of(
                "://not-a-uri",
                "ftp://example.test/mcp",
                "https:///no-host",
                "http:/no-host",
                "http://user:pass@127.0.0.1:8080/mcp",
                "http://127.0.0.1:8080/mcp?token=leak",
                "http://127.0.0.1:8080/mcp#frag")) {
            assertThatThrownBy(() -> cmd.resolveEndpoint(bad))
                    .as("invalid URL: %s", bad)
                    .isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6348")
    @Test
    @DisplayName("resolveEndpoint takes https of any host and http of a loopback host only, and refuses http of every other host")
    void plainHttpIsForALoopbackHostOnly() {
        McpCheckCommand cmd = command("tok", new ArrayList<>());

        for (String allowed : List.of("https://example.test/mcp", "https://10.0.0.5:8443/mcp", "http://127.0.0.1:8080/mcp",
                "http://127.1.2.3/mcp", "http://localhost/mcp", "HTTP://LOCALHOST:8080/mcp", "http://[::1]:8080/mcp")) {
            assertThat(cmd.resolveEndpoint(allowed)).as(allowed).isEqualTo(URI.create(allowed));
        }
        for (String refused : List.of("http://example.test/mcp", "http://example.test:80/mcp", "http://10.0.0.5:8080/mcp",
                "http://192.168.1.2/mcp", "http://0.0.0.0:8080/mcp", "http://[2001:db8::1]/mcp",
                "http://localhost.example.test/mcp", "http://127.0.0.1.example.test/mcp")) {
            assertThatThrownBy(() -> cmd.resolveEndpoint(refused)).as(refused).isInstanceOfSatisfying(UsageException.class,
                    e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6349")
    @Test
    @DisplayName("mcp-check with plain http of a remote host stops with INVALID_OPTION_VALUE before the token is read, the OAuth sign-in starts or anything is printed")
    void aRemotePlainHttpAddressStopsTheCommandFirst() {
        List<String> lines = new ArrayList<>();
        McpCheckCommand withoutToken = command("   ", lines);

        for (String arguments : List.of("--url=http://example.test/mcp", "--url=http://10.0.0.5:8080/mcp")) {
            assertThatThrownBy(() -> withoutToken.run(List.of(), new DefaultApplicationArguments(arguments)))
                    .as(arguments).isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
            assertThatThrownBy(() -> withoutToken.run(List.of(), new DefaultApplicationArguments(arguments, "--oauth")))
                    .as(arguments + " --oauth").isInstanceOfSatisfying(UsageException.class,
                            e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
        }
        assertThat(lines).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6350")
    @Test
    @DisplayName("MCHK-03 callTool translates authorization, unreachable, and generic failures without leaking messages")
    void callToolExceptionTranslation() {
        McpCheckCommand cmd = command("tok", new ArrayList<>());
        String shown = "http://127.0.0.1:8080/mcp";

        assertThat(cmd.callTool(shown, () -> "ok")).isEqualTo("ok");

        assertThatThrownBy(() -> cmd.callTool(shown, () -> {
            throw new RuntimeException("outer Bearer secret-xyz",
                    new McpHttpClientTransportAuthorizationException("401 Bearer secret-xyz", null, null));
        })).isInstanceOfSatisfying(FailureException.class, e -> {
            assertThat(e.code()).isEqualTo(ClientErrorCode.MCP_AUTHORIZATION_REFUSED);
            assertThat(e.getCause()).isNull();
            assertThat(e.arguments()).doesNotContain("secret-xyz");
        });

        assertThatThrownBy(() -> cmd.callTool(shown, () -> {
            throw new RuntimeException("outer", new IOException("connection refused"));
        })).isInstanceOfSatisfying(FailureException.class, e -> {
            assertThat(e.code()).isEqualTo(ClientErrorCode.MCP_UNREACHABLE);
            assertThat(e.getCause()).isNull();
        });

        assertThatThrownBy(() -> cmd.callTool(shown, () -> {
            throw new RuntimeException("outer", new UnresolvedAddressException());
        })).isInstanceOfSatisfying(FailureException.class, e -> {
            assertThat(e.code()).isEqualTo(ClientErrorCode.MCP_UNREACHABLE);
            assertThat(e.getCause()).isNull();
        });

        assertThatThrownBy(() -> cmd.callTool(shown, () -> {
            throw new IllegalStateException("Bearer secret-must-not-appear");
        })).isInstanceOfSatisfying(FailureException.class, e -> {
            assertThat(e.code()).isEqualTo(ClientErrorCode.MCP_FAILED);
            assertThat(e.getCause()).isNull();
            assertThat(e.arguments()).containsExactly(shown, "IllegalStateException");
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6351")
    @Test
    @DisplayName("CMP-12 mcp-check works with a server of the major version of ledger-cli only: another major version, or no version, is CLIENT_VERSION_UNSUPPORTED naming the server major (or a dash); the same major with any minor or patch passes")
    void theServerMustBeOfTheSameMajorVersion() {
        ProductVersion cli = ProductVersion.current();
        String shown = "https://ledger.example/mcp";
        for (String other : List.of(new ProductVersion(cli.major() + 1, 0, 0).text(),
                new ProductVersion(Math.max(0, cli.major() - 1), 2, 2).text())) {
            assertThatThrownBy(() -> McpCheckCommand.requireSameMajor(other, shown)).isInstanceOfSatisfying(
                    FailureException.class, e -> {
                        assertThat(e.code()).isEqualTo(ClientErrorCode.CLIENT_VERSION_UNSUPPORTED);
                        assertThat(e.arguments()).containsExactly(shown, cli.text(),
                                Integer.toString(ProductVersion.parse(other).orElseThrow().major()));
                    });
        }
        for (String none : new @Nullable String[] {null, "", "1.0", "dev"}) {
            assertThatThrownBy(() -> McpCheckCommand.requireSameMajor(none, shown)).isInstanceOfSatisfying(
                    FailureException.class, e -> assertThat(e.arguments()).containsExactly(shown, cli.text(), "-"));
        }
        McpCheckCommand.requireSameMajor(cli.text(), shown);
        McpCheckCommand.requireSameMajor(new ProductVersion(cli.major(), cli.minor() + 3, 0).text(), shown);
        McpCheckCommand.requireSameMajor(new ProductVersion(cli.major(), 0, 9).text(), shown);
        assertThat(McpCheckCommand.versionOf(null)).isEmpty();
        assertThat(McpCheckCommand.versionOf(Implementation.builder("veridger", cli.text()).build())).contains(cli.text());
    }
}
