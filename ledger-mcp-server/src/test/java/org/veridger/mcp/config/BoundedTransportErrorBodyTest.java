// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import io.modelcontextprotocol.spec.ProtocolVersions;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import reactor.core.publisher.Mono;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The body of an error that {@link BoundedStreamableServerTransportProvider} answers before a request is bound to a
 * session is a JSON-RPC 2.0 error, not a serialized exception. A client that is told the session is gone (404) has to
 * read that body to start a new session, and the body must not carry a stack trace or class names.
 */
@VeridgerKind("UNIT")
class BoundedTransportErrorBodyTest {

    private static final String UNKNOWN_SESSION = "00000000-0000-0000-0000-000000000000";
    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"" + McpSchema.METHOD_INITIALIZE
            + "\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"c\",\"version\":\"1\"}}}";
    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    @RegisterExtension
    private final TransportFixture fixture = new TransportFixture(rawMapper);
    private final ServerResponse.Context context = () -> List.of(new JacksonJsonHttpMessageConverter(rawMapper));
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);

    private BoundedStreamableServerTransportProvider transportFor(long maxSessions) {
        return fixture.create(false, null, Duration.ofSeconds(30), maxSessions, clock);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6677")
    @Test
    @DisplayName("ERR-BODY-01 a request with a session id that no session has (as after a restart) is 404 with a JSON-RPC error body, for POST, GET and DELETE")
    void unknownSessionIsJsonRpcNotFound() throws Exception {
        BoundedStreamableServerTransportProvider transport = transportFor(2L);

        assertJsonRpcError(send(transport, postRequest(TOOLS_LIST, UNKNOWN_SESSION)), HttpStatus.NOT_FOUND,
                McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
        assertJsonRpcError(send(transport, postRequest(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", UNKNOWN_SESSION)),
                HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");

        MockHttpServletRequest get = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        get.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        get.addHeader(HttpHeaders.MCP_SESSION_ID, UNKNOWN_SESSION);
        assertJsonRpcError(send(transport, get), HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Session not found");

        MockHttpServletRequest delete = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        delete.addHeader(HttpHeaders.MCP_SESSION_ID, UNKNOWN_SESSION);
        assertJsonRpcError(send(transport, delete), HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Session not found");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6678")
    @Test
    @DisplayName("ERR-BODY-02 a malformed message, a missing session id and a wrong Accept header are 400 with a JSON-RPC error body")
    void malformedRequestsAreJsonRpcBadRequest() throws Exception {
        BoundedStreamableServerTransportProvider transport = transportFor(2L);

        assertJsonRpcError(send(transport, postRequest("{not json", null)), HttpStatus.BAD_REQUEST,
                McpSchema.ErrorCodes.PARSE_ERROR, "Invalid message format");
        assertJsonRpcError(send(transport, postRequest(TOOLS_LIST, null)), HttpStatus.BAD_REQUEST,
                McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID required in mcp-session-id header");

        MockHttpServletRequest sseOnly = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        sseOnly.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        assertJsonRpcError(send(transport, sseOnly), HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Invalid Accept header. Expected both application/json and text/event-stream");

        MockHttpServletRequest jsonOnly = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        jsonOnly.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE);
        assertJsonRpcError(send(transport, jsonOnly), HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Invalid Accept header. Expected both application/json and text/event-stream");

        MockHttpServletRequest getJson = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        getJson.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE);
        assertJsonRpcError(send(transport, getJson), HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Invalid Accept header. Expected TEXT_EVENT_STREAM");

        MockHttpServletRequest deleteWithoutSession = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        assertJsonRpcError(send(transport, deleteWithoutSession), HttpStatus.BAD_REQUEST,
                McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID required in mcp-session-id header");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8088")
    @Test
    @DisplayName("an Accept header that names both types with parameters is accepted, and a type with q=0 counts as not accepted")
    void theAcceptHeaderIsReadWithItsParameters() throws Exception {
        BoundedStreamableServerTransportProvider transport = transportFor(2L);

        assertJsonRpcError(send(transport, postAccepting("application/json;q=0.9, text/event-stream;charset=utf-8")),
                HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
        assertJsonRpcError(send(transport, postAccepting("application/json, text/event-stream;q=0")),
                HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Invalid Accept header. Expected both application/json and text/event-stream");

        MockHttpServletRequest get = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        get.addHeader("Accept", "text/event-stream;charset=utf-8");
        get.addHeader(HttpHeaders.MCP_SESSION_ID, UNKNOWN_SESSION);
        assertJsonRpcError(send(transport, get), HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
    }

    private static MockHttpServletRequest postAccepting(String accept) {
        MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        request.addHeader("Accept", accept);
        request.addHeader(HttpHeaders.MCP_SESSION_ID, UNKNOWN_SESSION);
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent(TOOLS_LIST.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6679")
    @Test
    @DisplayName("ERR-BODY-03 an initialize that cannot be served (no session factory yet) is 503 with a JSON-RPC internal error body")
    void initializeWithoutFactoryIsJsonRpcServiceUnavailable() throws Exception {
        assertJsonRpcError(send(transportFor(2L), postRequest(INITIALIZE, null)), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Session factory not initialized");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6680")
    @Test
    @DisplayName("ERR-BODY-04 an initialize when every session slot is in use and none can be reclaimed is 503 with a JSON-RPC internal error body; the first one was served")
    void initializeAtCapacityIsJsonRpcServiceUnavailable() throws Exception {
        BoundedStreamableServerTransportProvider transport = transportFor(1L);
        McpStreamableServerSession session = mock(McpStreamableServerSession.class);
        when(session.getId()).thenReturn("session-one");
        when(session.closeGracefully()).thenReturn(Mono.empty());
        transport.setSessionFactory(_ -> new McpStreamableServerSession.McpStreamableServerSessionInit(session,
                Mono.just(McpSchema.InitializeResult.builder(ProtocolVersions.MCP_2025_03_26,
                        McpSchema.ServerCapabilities.builder().tools(true).build(),
                        McpSchema.Implementation.builder("veridger-test", "1.0.0").build()).build())));

        Answer first = send(transport, postRequest(INITIALIZE, null));
        assertThat(first.status()).isEqualTo(HttpStatus.OK);
        assertThat(first.body()).contains("\"result\"");

        assertJsonRpcError(send(transport, postRequest(INITIALIZE, null)), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Maximum number of concurrent sessions reached");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6681")
    @Test
    @DisplayName("ERR-BODY-05 an initialize that the session factory refuses is 400 with a JSON-RPC invalid params error body")
    void initializeRefusedByTheFactoryIsJsonRpcBadRequest() throws Exception {
        BoundedStreamableServerTransportProvider transport = transportFor(2L);
        transport.setSessionFactory(_ -> {
            throw new IllegalArgumentException("refused");
        });

        assertJsonRpcError(send(transport, postRequest(INITIALIZE, null)), HttpStatus.BAD_REQUEST,
                McpSchema.ErrorCodes.INVALID_PARAMS, "Failed to initialize session");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6682")
    @Test
    @DisplayName("ERR-BODY-06 requests received after shutdown starts return 503 with a JSON-RPC error body")
    void requestsDuringShutdownReturnJsonRpcServiceUnavailable() throws Exception {
        BoundedStreamableServerTransportProvider transport = transportFor(2L);
        transport.closeGracefully().block();

        assertJsonRpcError(send(transport, postRequest(INITIALIZE, null)), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");

        MockHttpServletRequest getReq = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        getReq.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        getReq.addHeader(HttpHeaders.MCP_SESSION_ID, "any-session");
        assertJsonRpcError(send(transport, getReq), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");

        MockHttpServletRequest delReq = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        delReq.addHeader(HttpHeaders.MCP_SESSION_ID, "any-session");
        assertJsonRpcError(send(transport, delReq), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
    }

    /** The answer of the transport: its status and its content type, and the body as the servlet writes it. */
    private record Answer(HttpStatus status, @Nullable MediaType contentType, String body) {
    }

    private Answer send(BoundedStreamableServerTransportProvider transport, MockHttpServletRequest servletRequest)
            throws Exception {
        ServerRequest request = ServerRequest.create(servletRequest, List.of(new StringHttpMessageConverter()));
        HandlerFunction<ServerResponse> handler = transport.getRouterFunction().route(request).orElseThrow();
        ServerResponse response = handler.handle(request);
        MockHttpServletResponse written = new MockHttpServletResponse();
        response.writeTo(servletRequest, written, context);
        return new Answer(HttpStatus.valueOf(written.getStatus()), response.headers().getContentType(),
                written.getContentAsString(StandardCharsets.UTF_8));
    }

    private void assertJsonRpcError(Answer answer, HttpStatus status, int code, String message) {
        assertThat(answer.status()).isEqualTo(status);
        assertThat(answer.contentType()).isNotNull();
        assertThat(MediaType.APPLICATION_JSON.isCompatibleWith(answer.contentType())).isTrue();
        Map<String, @Nullable Object> body = rawMapper.readValue(answer.body(), new TypeReference<>() {
        });
        // exactly the three members of a JSON-RPC error response; the id is present and null (the id is unknown)
        assertThat(body).containsOnlyKeys("jsonrpc", "id", "error");
        assertThat(body.get("jsonrpc")).isEqualTo("2.0");
        assertThat(body).containsEntry("id", null);
        Map<String, Object> error = rawMapper.convertValue(body.get("error"),
                new TypeReference<>() {
                });
        assertThat(error).containsOnlyKeys("code", "message");
        assertThat(error.get("code")).isEqualTo(code);
        assertThat(error.get("message")).isEqualTo(message);
        // nothing of a serialized exception reaches the client
        assertThat(answer.body()).doesNotContain("stackTrace", "className", "localizedMessage", "suppressed",
                "io.modelcontextprotocol", "org.veridger", "java.lang");
    }

    private static MockHttpServletRequest postRequest(String body, @Nullable String sessionId) {
        MockHttpServletRequest req = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        req.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
        req.setContentType(MediaType.APPLICATION_JSON_VALUE);
        if (sessionId != null) {
            req.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
        }
        req.setContent(body.getBytes(StandardCharsets.UTF_8));
        return req;
    }
}
