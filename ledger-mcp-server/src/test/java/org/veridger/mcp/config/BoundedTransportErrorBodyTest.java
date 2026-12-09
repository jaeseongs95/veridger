// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import reactor.core.publisher.Mono;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The body of an error that {@link BoundedStreamableServerTransportProvider} answers before a request is bound to a
 * session is a JSON-RPC 2.0 error, not a serialized exception. A client that is told the session is gone (404) has to
 * read that body to start a new session, and the body must not carry a stack trace or class names.
 */
class BoundedTransportErrorBodyTest {

    private static final String UNKNOWN_SESSION = "00000000-0000-0000-0000-000000000000";
    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"" + McpSchema.METHOD_INITIALIZE
            + "\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"c\",\"version\":\"1\"}}}";
    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    private final JacksonMcpJsonMapper mcpMapper = new JacksonMcpJsonMapper(rawMapper);
    private final ServerResponse.Context context = () -> List.of(new JacksonJsonHttpMessageConverter(rawMapper));
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);

    private BoundedStreamableServerTransportProvider transport;

    @AfterEach
    void tearDown() {
        if (transport != null) {
            transport.closeGracefully().block();
            transport = null;
        }
    }

    @Test
    @DisplayName("ERR-BODY-01 a request with a session id that no session has (as after a restart) is 404 with a JSON-RPC error body, for POST, GET and DELETE")
    void unknownSessionIsJsonRpcNotFound() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 2L, clock);

        assertJsonRpcError(send(postRequest(TOOLS_LIST, UNKNOWN_SESSION)), HttpStatus.NOT_FOUND,
                McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");
        assertJsonRpcError(send(postRequest(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", UNKNOWN_SESSION)),
                HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST, "Session not found");

        MockHttpServletRequest get = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        get.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        get.addHeader(HttpHeaders.MCP_SESSION_ID, UNKNOWN_SESSION);
        assertJsonRpcError(send(get), HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Session not found");

        MockHttpServletRequest delete = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        delete.addHeader(HttpHeaders.MCP_SESSION_ID, UNKNOWN_SESSION);
        assertJsonRpcError(send(delete), HttpStatus.NOT_FOUND, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Session not found");
    }

    @Test
    @DisplayName("ERR-BODY-02 a malformed message, a missing session id and a wrong Accept header are 400 with a JSON-RPC error body")
    void malformedRequestsAreJsonRpcBadRequest() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 2L, clock);

        assertJsonRpcError(send(postRequest("{not json", null)), HttpStatus.BAD_REQUEST,
                McpSchema.ErrorCodes.PARSE_ERROR, "Invalid message format");
        assertJsonRpcError(send(postRequest(TOOLS_LIST, null)), HttpStatus.BAD_REQUEST,
                McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID required in mcp-session-id header");

        MockHttpServletRequest sseOnly = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        sseOnly.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        assertJsonRpcError(send(sseOnly), HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Invalid Accept header. Expected both application/json and text/event-stream");

        MockHttpServletRequest getJson = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        getJson.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE);
        assertJsonRpcError(send(getJson), HttpStatus.BAD_REQUEST, McpSchema.ErrorCodes.INVALID_REQUEST,
                "Invalid Accept header. Expected TEXT_EVENT_STREAM");

        MockHttpServletRequest deleteWithoutSession = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        assertJsonRpcError(send(deleteWithoutSession), HttpStatus.BAD_REQUEST,
                McpSchema.ErrorCodes.INVALID_REQUEST, "Session ID required in mcp-session-id header");
    }

    @Test
    @DisplayName("ERR-BODY-03 an initialize that cannot be served (no session factory yet) is 503 with a JSON-RPC internal error body")
    void initializeWithoutFactoryIsJsonRpcServiceUnavailable() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 2L, clock);

        assertJsonRpcError(send(postRequest(INITIALIZE, null)), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Session factory not initialized");
    }

    @Test
    @DisplayName("ERR-BODY-04 an initialize when every session slot is in use and none can be reclaimed is 503 with a JSON-RPC internal error body; the first one was served")
    void initializeAtCapacityIsJsonRpcServiceUnavailable() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 1L, clock);
        McpStreamableServerSession session = mock(McpStreamableServerSession.class);
        when(session.getId()).thenReturn("session-one");
        when(session.closeGracefully()).thenReturn(Mono.empty());
        transport.setSessionFactory(request -> new McpStreamableServerSession.McpStreamableServerSessionInit(session,
                Mono.just(McpSchema.InitializeResult.builder(ProtocolVersions.MCP_2025_03_26,
                        McpSchema.ServerCapabilities.builder().tools(true).build(),
                        McpSchema.Implementation.builder("veridger-test", "1.0.0").build()).build())));

        Answer first = send(postRequest(INITIALIZE, null));
        assertThat(first.status()).isEqualTo(HttpStatus.OK);
        assertThat(first.body()).contains("\"result\"");

        assertJsonRpcError(send(postRequest(INITIALIZE, null)), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Maximum number of concurrent sessions reached");
    }

    @Test
    @DisplayName("ERR-BODY-05 an initialize that the session factory refuses is 400 with a JSON-RPC invalid params error body")
    void initializeRefusedByTheFactoryIsJsonRpcBadRequest() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 2L, clock);
        transport.setSessionFactory(request -> {
            throw new IllegalArgumentException("refused");
        });

        assertJsonRpcError(send(postRequest(INITIALIZE, null)), HttpStatus.BAD_REQUEST,
                McpSchema.ErrorCodes.INVALID_PARAMS, "Failed to initialize session");
    }
    @Test
    @DisplayName("ERR-BODY-06 requests received after shutdown starts return 503 with a JSON-RPC error body")
    void requestsDuringShutdownReturnJsonRpcServiceUnavailable() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 2L, clock);
        transport.closeGracefully().block();

        assertJsonRpcError(send(postRequest(INITIALIZE, null)), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");

        MockHttpServletRequest getReq = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        getReq.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        getReq.addHeader(HttpHeaders.MCP_SESSION_ID, "any-session");
        assertJsonRpcError(send(getReq), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");

        MockHttpServletRequest delReq = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        delReq.addHeader(HttpHeaders.MCP_SESSION_ID, "any-session");
        assertJsonRpcError(send(delReq), HttpStatus.SERVICE_UNAVAILABLE,
                McpSchema.ErrorCodes.INTERNAL_ERROR, "Server is shutting down");
    }

    /** The answer of the transport: its status and its content type, and the body as the servlet writes it. */
    private record Answer(HttpStatus status, MediaType contentType, String body) {
    }

    private Answer send(MockHttpServletRequest servletRequest) throws Exception {
        ServerRequest request = ServerRequest.create(servletRequest, List.of(new StringHttpMessageConverter()));
        HandlerFunction<ServerResponse> handler = transport.getRouterFunction().route(request).orElseThrow();
        ServerResponse response = handler.handle(request);
        MockHttpServletResponse written = new MockHttpServletResponse();
        response.writeTo(servletRequest, written, context);
        return new Answer(HttpStatus.valueOf(written.getStatus()), response.headers().getContentType(),
                written.getContentAsString(StandardCharsets.UTF_8));
    }

    private void assertJsonRpcError(Answer answer, HttpStatus status, int code, String message) throws Exception {
        assertThat(answer.status()).isEqualTo(status);
        assertThat(answer.contentType()).isNotNull();
        assertThat(MediaType.APPLICATION_JSON.isCompatibleWith(answer.contentType())).isTrue();
        Map<String, Object> body = rawMapper.readValue(answer.body(), new TypeReference<Map<String, Object>>() {
        });
        // exactly the three members of a JSON-RPC error response; the id is present and null (the id is unknown)
        assertThat(body).containsOnlyKeys("jsonrpc", "id", "error");
        assertThat(body.get("jsonrpc")).isEqualTo("2.0");
        assertThat(body).containsEntry("id", null);
        Map<String, Object> error = rawMapper.convertValue(body.get("error"),
                new TypeReference<Map<String, Object>>() {
                });
        assertThat(error).containsOnlyKeys("code", "message");
        assertThat(error.get("code")).isEqualTo(code);
        assertThat(error.get("message")).isEqualTo(message);
        // nothing of a serialized exception reaches the client
        assertThat(answer.body()).doesNotContain("stackTrace", "className", "localizedMessage", "suppressed",
                "io.modelcontextprotocol", "org.veridger", "java.lang");
    }

    private static MockHttpServletRequest postRequest(String body, String sessionId) {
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
