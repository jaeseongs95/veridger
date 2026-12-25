// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.McpHttpClientTransportAuthorizationException;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import io.modelcontextprotocol.spec.McpSchema.ListToolsResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ApplicationArguments;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;
import org.veridger.attestation.ProductVersion;
import org.veridger.client.ClientCommand;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.HttpConnections;
import org.veridger.commandline.CliOptions;
import org.veridger.commandline.CliOutput;
import org.veridger.commandline.Command;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.SecretOptions;
import org.veridger.commandline.UsageException;
import org.veridger.domain.rule.ToolContract;
import org.veridger.hookclient.WebAddress;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code mcp-check [--url=<url>]}: connects to a running ledger MCP server with the MCP Java SDK client (the SDK the server
 * runs on) over Streamable HTTP, lists its tools and checks that every tool of {@link ToolContract} is there; it prints
 * how many tools the server lists. The URL defaults to the local server (loopback and the MCP port of {@link InstallDefaults}); it is
 * {@code scheme://host[:port][/path]} without user information, query or fragment, so that nothing secret can be part of
 * it; the scheme is {@code https}, or {@code http} for a loopback host only, so that the token never goes to a remote host in
 * the clear ({@link WebAddress}). The bearer token is the setting {@code ledger.mcp.token}, the key that the MCP server reads
 * its token from too (on the host of the server it comes from the secret store, stored with
 * {@code secret-set ledger.mcp.token}), and else the token of the saved connection of this PC when that is one with the same server;
 * the runner refuses a token given as an option. The command needs no database.
 *
 * <p>Every failure is exit code 1 with a message that never contains the token or the text of what the client throws
 * (that can hold request headers): the token is missing, the URL cannot be reached, the server refused the request (a
 * wrong bearer token, or a host name that is not on its allow list: 401 or 403), the answer is not an MCP answer, or
 * tools are missing (their names are shown).
 *
 * <p>The client reports every failure of the transport as an unchecked exception whose type depends on the layer that
 * failed (the SDK, Reactor, the JDK HTTP client), so the command catches {@link RuntimeException} here and nowhere else in
 * the CLI, sorts the cause chain by type, and rethrows every case as a {@link FailureException}. The cause is not attached
 * and the messages of the chain are left out of the output and the failure: what the client throws can carry the
 * request, whose headers hold the bearer token, so a message or a stack trace could leak it. The diagnosis is kept without
 * the messages: the exception class names of the whole chain are a warning of the command, and the message of an unclassified
 * failure names them too, so nothing is swallowed.
 */
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class McpCheckCommand implements Command {

    static final String URL = "url";
    public static final String OAUTH = "oauth";

    private static final String DEFAULT_PATH = "/mcp";
    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    private final InstallDefaults defaults;
    private final McpJsonMapper json;
    private final OAuthAccessTokenProvider tokens;
    private final SavedConnection connection;
    private final HttpConnections connections;

    /** The {@code JsonMapper} bean of Spring Boot, as the MCP client of this command writes its JSON with it. */
    @Bean
    static McpJsonMapper mcpJson(JsonMapper json) {
        return new JacksonMcpJsonMapper(json);
    }

    /** The address the MCP server binds to by default (the server listens on {@code 127.0.0.1} only, see {@code LoopbackOnly} of the MCP server): loopback, the MCP port of {@link InstallDefaults}. */
    private String defaultUrl() {
        return "http://127.0.0.1:" + defaults.mcpPort() + DEFAULT_PATH;
    }

    @Override
    public ClientCommand name() {
        return ClientCommand.MCP_CHECK;
    }

    @Override
    public Set<String> options() {
        return Set.of(URL, OAUTH);
    }

    @Override
    public void run(List<String> operands, ApplicationArguments arguments, CommandCall call) {
        if (!operands.isEmpty()) {
            throw new UsageException(ErrorCode.TOO_MANY_ARGUMENTS);
        }
        URI uri = endpoint(CliOptions.value(arguments, URL).orElseGet(this::defaultUrl));
        String token = CliOptions.flag(arguments, OAUTH) ? tokens.login(call, uri) : storedToken(call, uri);
        String shown = uri.getScheme() + "://" + uri.getRawAuthority() + path(uri);
        McpToolNamespace namespace;
        try (McpSyncClient client = openClient(uri, token, TIMEOUT, call.output())) {
            requireSameMajor(versionOf(client.getServerInfo()).orElse(""), shown);
            namespace = requireTools(client, shown, ToolContract.all(), call.output());
        }
        call.output().info(call.messages().get("mcp-check.ok", shown, String.valueOf(namespace.listed().size()),
                String.valueOf(ToolContract.all().size())));
    }

    /** The version that the server named when the connection started, if it named one. */
    static Optional<String> versionOf(@Nullable Implementation serverInfo) {
        return Optional.ofNullable(serverInfo).map(Implementation::version);
    }

    /**
     * This program works with a server of its own major version only, whatever the minor and patch versions
     * (docs/compatibility.md): the version the server names when the connection starts ({@code serverInfo}) is compared before
     * anything else is checked, so a server of another major version is told as such instead of as missing tools.
     *
     * @param serverVersion the version in the {@code serverInfo} of the server, empty or {@code null} when it named none
     * @throws FailureException {@link ClientErrorCode#CLIENT_VERSION_UNSUPPORTED} with the major version of the server, or a dash
     *         when it named no version
     */
    static void requireSameMajor(@Nullable String serverVersion, String shown) {
        ProductVersion cli = ProductVersion.current();
        Optional<ProductVersion> server = ProductVersion.parse(serverVersion);
        if (!server.map(version -> version.compatibleWith(cli)).orElse(false)) {
            throw new FailureException(ClientErrorCode.CLIENT_VERSION_UNSUPPORTED, shown, cli.text(),
                    server.map(version -> Integer.toString(version.major())).orElse("-"));
        }
    }

    /**
     * The URL as given: {@code https}, or plain {@code http} for a loopback host only ({@link WebAddress}: the bearer token
     * and the OAuth credentials are sent there, so they never go to a remote host in the clear), a host, and nothing that
     * could carry a secret.
     */
    private static URI endpoint(String text) {
        URI uri;
        try {
            uri = URI.create(text.strip());
        } catch (IllegalArgumentException notAUri) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE, notAUri);
        }
        if (!WebAddress.isAllowed(uri) || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw new UsageException(ErrorCode.INVALID_OPTION_VALUE);
        }
        return uri;
    }

    private static String path(URI uri) {
        String path = uri.getRawPath();
        return path == null || path.isEmpty() || "/".equals(path) ? DEFAULT_PATH : path;
    }

    /** Lists tools once and resolves the direct or portal-prefixed namespace containing every required name. */
    public McpToolNamespace requireTools(McpSyncClient client, String shown, List<String> required, CliOutput output) {
        List<String> names = callTool(shown, output, () -> {
            ListToolsResult page = client.listTools();
            List<String> listed = new ArrayList<>(page.tools().stream().map(Tool::name).toList());
            while (page.nextCursor() != null) {
                page = client.listTools(page.nextCursor());
                listed.addAll(page.tools().stream().map(Tool::name).toList());
            }
            return listed;
        });
        return McpToolNamespace.require(names, required, shown);
    }

    /** Resolves {@code --url} when non-null or the default loopback MCP endpoint from {@link InstallDefaults}. */
    public URI resolveEndpoint(@Nullable String urlOption) {
        return endpoint(urlOption == null ? defaultUrl() : urlOption);
    }

    /**
     * The bearer token in the settings of the call, else the one of the saved connection when that is one with this server, or a
     * refusal with {@link ClientErrorCode#MCP_TOKEN_MISSING}.
     */
    String storedToken(CommandCall call, URI uri) {
        return Optional.ofNullable(call.settings().getProperty(SecretOptions.MCP_TOKEN)).filter(token -> !token.isBlank())
                .or(() -> connection.tokenOf(URI.create(shown(uri))))
                .orElseThrow(() -> new FailureException(ClientErrorCode.MCP_TOKEN_MISSING));
    }

    /** Formats {@code uri} for log/error messages without query, fragment, or user info. */
    public String shown(URI uri) {
        return uri.getScheme() + "://" + uri.getRawAuthority() + path(uri);
    }

    /** Opens and initializes an authenticated {@link McpSyncClient} against {@code uri}. */
    public McpSyncClient openClient(URI uri, String token, Duration timeout, CliOutput output) {
        String base = uri.getScheme() + "://" + uri.getRawAuthority();
        String shown = shown(uri);
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport.builder(base)
                .endpoint(path(uri))
                .jsonMapper(json)
                .connectTimeout(timeout)
                .customizeClient(connections::applyTo)
                .addHttpRequestCustomizer((request, _, _, _, _) ->
                        request.header("Authorization", "Bearer " + token))
                .build();
        try {
            McpSyncClient client = McpClient.sync(transport).requestTimeout(timeout).initializationTimeout(timeout)
                    .build();
            client.initialize();
            return client;
        } catch (RuntimeException failure) {
            throw translate(failure, shown, output);
        }
    }

    /** Executes an MCP client call and translates any SDK/transport failure to a safe {@link FailureException}. */
    public <T> T callTool(String shown, CliOutput output, Supplier<T> action) {
        try {
            return action.get();
        } catch (RuntimeException failure) {
            throw translate(failure, shown, output);
        }
    }

    /** Sorts the failure of the client by the type found in its cause chain; no text of an exception is passed on. */
    private static FailureException translate(RuntimeException failure, String shown, CliOutput output) {
        List<String> chain = new ArrayList<>();
        boolean refused = false;
        boolean unreachable = false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            chain.add(cause.getClass().getSimpleName());
            refused |= cause instanceof McpHttpClientTransportAuthorizationException;
            unreachable |= cause instanceof IOException || cause instanceof UnresolvedAddressException;
        }
        output.warn("the MCP check of " + shown + " failed; exception chain (class names only, the messages can hold the request): "
                + String.join(" <- ", chain));
        if (refused) {
            return new FailureException(ClientErrorCode.MCP_AUTHORIZATION_REFUSED, shown);
        }
        if (unreachable) {
            return new FailureException(ClientErrorCode.MCP_UNREACHABLE, shown);
        }
        return new FailureException(ClientErrorCode.MCP_FAILED, shown,
                String.join(" <- ", chain));
    }
}
