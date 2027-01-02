// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.InitializeResult;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.WriteOutputs.Whoami;
import org.springframework.context.ApplicationContext;
import org.springframework.context.MessageSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * MCC cases about the transport and its guards: the handshake, the bearer, the Host and Origin headers, the health
 * endpoint, bad requests, the language of an error.
 */
@VeridgerKind("INT")
@McpServerTest
@RequiredArgsConstructor
class TransportTest {

    private static final Header BEARER = Header.bearer(McpTestSettings.TOKEN);

    private final MessageSource messages;

    // ------------------------------------------------------------------------------------------------ MCC-014

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1044")
    @Test
    @DisplayName("MCC-014: initialize over Streamable HTTP announces tools.listChanged and a session id")
    void initializeAnnouncesListChangedAndASession(RawHttp http) {
        Reply reply = http.initializeOnly(BEARER);
        InitializeResult result = http.initializeResult(reply);

        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.header("Mcp-Session-Id")).isPresent().get().asString().isNotBlank();
        assertThat(result.capabilities().tools().listChanged()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1047")
    @Test
    @DisplayName("MCC-014: DELETE closes the session, a later request with its id fails")
    void deleteClosesTheSession(RawHttp http) {
        String session = http.openSession(BEARER);
        Reply before = http.listTools(session, BEARER);

        Reply closed = http.delete("/mcp", BEARER, Header.session(session));
        Reply after = http.listTools(session, BEARER);

        assertThat(before.status()).isEqualTo(200);
        assertThat(closed.status()).isEqualTo(200);
        assertThat(after.status()).isEqualTo(404);
    }

    // ------------------------------------------------------------------------------------------------ MCC-015

    /** An initialize request with the headers and the status it must get. */
    private record Bearer(String name, List<Header> headers, int status) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Bearer> bearers() {
        return Stream.of(
                new Bearer("no bearer", List.of(), 401),
                new Bearer("a wrong bearer", List.of(Header.bearer(McpTestSettings.TOKEN + "x")), 401),
                new Bearer("a wrong bearer of the same length",
                        List.of(Header.bearer("X" + McpTestSettings.TOKEN.substring(1))), 401),
                new Bearer("the right bearer", List.of(BEARER), 200));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1140")
    @ParameterizedTest(name = "{0}")
    @MethodSource("bearers")
    @DisplayName("MCC-015: no bearer and a wrong one are 401, the right one is 200")
    void theBearerDecides(Bearer bearer, RawHttp http) {
        Reply reply = http.initializeOnly(bearer.headers().toArray(new Header[0]));

        assertThat(reply.status()).isEqualTo(bearer.status());
    }

    // ------------------------------------------------------------------------------------------------ MCC-016

    /** A Host header (a function of the server port) and the status of an initialize request that carries it. */
    private record HostHeader(String name, IntFunction<String> host, int status) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<HostHeader> hosts() {
        return Stream.of(
                new HostHeader("an allowed host", _ -> McpTestSettings.ALLOWED_HOST, 200),
                new HostHeader("an allowed host with the port", port -> McpTestSettings.ALLOWED_HOST + ":" + port,
                        200),
                new HostHeader("an allowed host in mixed case",
                        _ -> McpTestSettings.ALLOWED_HOST.toUpperCase(Locale.ROOT), 200),
                new HostHeader("a host that is not listed", _ -> "rebinding.example", 403),
                new HostHeader("a host that is not listed with the port", port -> "rebinding.example:" + port, 403));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1141")
    @ParameterizedTest(name = "{0}")
    @MethodSource("hosts")
    @DisplayName("MCC-016: the Host header must be on the allow list (any case, with or without a port), otherwise 403")
    void theHostHeaderIsChecked(HostHeader host, RawHttp http, ApplicationContext context) {
        int port = context.getEnvironment().getRequiredProperty("local.server.port", Integer.class);

        Reply reply = http.initializeOnly(BEARER, Header.host(host.host().apply(port)));

        assertThat(reply.status()).isEqualTo(host.status());
    }

    // ------------------------------------------------------------------------------------------------ MCC-018

    /** The body of the health endpoint: the status and the names of the health groups, nothing else. */
    private record Health(List<String> groups, String status) {
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1045")
    @Test
    @DisplayName("MCC-018: GET /healthz without a bearer is 200 with the status and the group names only")
    void healthzIsOpenAndTerse(RawHttp http, McpSession session) {
        Reply reply = http.get("/healthz");

        Health health = session.mapper().readValue(reply.body(), Health.class);
        assertThat(reply.status()).isEqualTo(200);
        assertThat(health.groups()).containsExactly("liveness", "readiness");
        assertThat(health.status()).isEqualTo("UP");
        // a body with any other key (components, details) would not survive the round trip through the record
        assertThat(session.mapper().writeValueAsString(health)).isEqualTo(reply.body());
    }

    static Stream<String> otherActuatorPaths() {
        return Stream.of("/actuator", "/actuator/health", "/health", "/env", "/beans", "/metrics", "/info",
                "/loggers", "/mappings", "/configprops", "/heapdump", "/threaddump");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1039")
    @ParameterizedTest(name = "{0}")
    @MethodSource("otherActuatorPaths")
    @DisplayName("MCC-018: no other Actuator endpoint is exposed (404 even with the bearer)")
    void otherActuatorEndpointsAreNotThere(String path, RawHttp http) {
        assertThat(http.get(path, BEARER).status()).isEqualTo(404);
    }

    // ------------------------------------------------------------------------------------------------ MCC-019

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1046")
    @Test
    @DisplayName("MCC-019: an unknown tool is a JSON-RPC error, writes nothing, and the session keeps serving")
    void anUnknownToolIsAProtocolError(McpSession session, Scenario scenario) {
        assertThatThrownBy(() -> session.call("no_such_tool", new Calls.Nothing()))
                .isInstanceOfSatisfying(McpError.class, error -> {
                    assertThat(error.getJsonRpcError().code()).isEqualTo(McpSchema.ErrorCodes.INVALID_PARAMS);
                    assertThat(String.valueOf(error.getJsonRpcError().data())).contains("no_such_tool");
                });

        assertThat(Ledger.history(session, scenario.projectId())).isEmpty();
        assertThat(session.ok("ledger_whoami", Calls.Whoami.as(Scenario.AUTHOR), Whoami.class).author())
                .isEqualTo(Scenario.AUTHOR);
    }

    /** A request body that is not a valid JSON-RPC message and what the server must make of it. */
    private record BadFrame(String name, Function<McpSession, String> body) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<BadFrame> badFrames() {
        return Stream.of(
                new BadFrame("a JSON text cut in the middle",
                        session -> session.mapper().writeValueAsString(Calls.Whoami.as(Scenario.AUTHOR))
                                .substring(0, 12)),
                new BadFrame("valid JSON that is no JSON-RPC message",
                        session -> session.mapper().writeValueAsString(new Calls.Nothing())),
                new BadFrame("a text that is not JSON at all", _ -> "this is not JSON"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1139")
    @ParameterizedTest(name = "{0}")
    @MethodSource("badFrames")
    @DisplayName("MCC-019: a malformed frame is a client error (never a 500), writes nothing, the server keeps serving")
    void aMalformedFrameIsAClientError(BadFrame frame, RawHttp http, McpSession session, Scenario scenario) {
        String sessionId = http.openSession(BEARER);
        try {
            Reply reply = http.postText("/mcp", frame.body().apply(session), BEARER, Header.session(sessionId));
            Reply after = http.callTool(sessionId, "ledger_whoami", Calls.Whoami.as(Scenario.AUTHOR), BEARER);

            assertThat(reply.status()).isBetween(400, 499);
            assertThat(Ledger.history(session, scenario.projectId())).isEmpty();
            assertThat(after.status()).isEqualTo(200);
        } finally {
            http.delete("/mcp", BEARER, Header.session(sessionId));
        }
    }

    // ------------------------------------------------------------------------------------------------ MCC-021

    static Stream<String> languages() {
        return Stream.of("ko", "en", "fr-CA", "ko-KR,en;q=0.5");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1042")
    @ParameterizedTest(name = "Accept-Language {0}")
    @MethodSource("languages")
    @DisplayName("MCC-021 (superseded: model-facing text is English only): an error call returns the English message "
            + "and the same token whatever Accept-Language says")
    void anErrorIsEnglishWhateverTheLanguage(String language, RawHttp http, McpSession session) {
        String sessionId = http.openSession(BEARER);
        String english = messages.getMessage("error.HOST_ATTESTATION_REQUIRED", null, Locale.ENGLISH);
        String korean = messages.getMessage("error.HOST_ATTESTATION_REQUIRED", null, Locale.KOREAN);

        CallToolResult result;
        try {
            result = http.toolResult(http.callTool(sessionId, "ledger_whoami", Calls.Whoami.withoutAttestation(), BEARER,
                    Header.language(language)));
        } finally {
            http.delete("/mcp", BEARER, Header.session(sessionId));
        }

        assertThat(korean).as("the Korean bundle must differ, or this case proves nothing").isNotEqualTo(english);
        assertThat(result.isError()).isTrue();
        assertThat(McpSession.text(result)).isEqualTo("HOST_ATTESTATION_REQUIRED: " + english);
        assertThat(session.error(result).code()).isEqualTo("HOST_ATTESTATION_REQUIRED");
    }

    // ------------------------------------------------------------------------------------------------ MCC-022

    /** An Origin header (or none) and the status of an initialize request that carries it. */
    private record OriginHeader(String name, List<Header> headers, int status) {

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<OriginHeader> origins() {
        return Stream.of(
                new OriginHeader("no Origin (not a browser)", List.of(), 200),
                new OriginHeader("an allowed Origin", List.of(Header.origin(McpTestSettings.ALLOWED_ORIGIN)), 200),
                new OriginHeader("an allowed Origin in capitals",
                        List.of(Header.origin(McpTestSettings.ALLOWED_ORIGIN.toUpperCase(Locale.ROOT))), 200),
                new OriginHeader("an Origin that is not listed", List.of(Header.origin("http://evil.example")), 403),
                new OriginHeader("the Origin null of a sandboxed page", List.of(Header.origin("null")), 403));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-1142")
    @ParameterizedTest(name = "{0}")
    @MethodSource("origins")
    @DisplayName("MCC-022: a browser request from an Origin that is not allowed is refused with 403")
    void theOriginIsChecked(OriginHeader origin, RawHttp http) {
        Header[] headers = Stream.concat(Stream.of(BEARER), origin.headers().stream()).toArray(Header[]::new);

        Reply reply = http.initializeOnly(headers);

        assertThat(reply.status()).isEqualTo(origin.status());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9520")
    @Test
    @DisplayName("SEC-MCP-05: /healthz rejects disallowed browser Origin and duplicate Origin headers (401 anonymous, 403 authenticated)")
    void theOriginOfTheHealthEndpointIsChecked(RawHttp http) {
        Header allowed = Header.origin(McpTestSettings.ALLOWED_ORIGIN);
        Header evil = Header.origin("https://evil.example");

        assertThat(http.get("/healthz", allowed).status()).isEqualTo(200);
        for (Header[] refused : List.of(new Header[] {evil}, new Header[] {allowed, evil})) {
            assertThat(http.get("/healthz", refused).status()).isEqualTo(401);
            Header[] authenticated = Stream.concat(Stream.of(BEARER), Stream.of(refused)).toArray(Header[]::new);
            assertThat(http.get("/healthz", authenticated).status()).isEqualTo(403);
        }
    }
}
