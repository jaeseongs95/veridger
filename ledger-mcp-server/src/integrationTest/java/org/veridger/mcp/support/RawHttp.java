// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.ClientCapabilities;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import io.modelcontextprotocol.spec.McpSchema.InitializeRequest;
import io.modelcontextprotocol.spec.McpSchema.InitializeResult;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCNotification;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCRequest;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCResponse;
import io.modelcontextprotocol.spec.ProtocolVersions;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;
import java.util.stream.Collectors;
import org.veridger.testing.TestHttp;
import tools.jackson.databind.json.JsonMapper;

/**
 * Plain HTTP to the running server ({@link TestHttp}) for the cases that are about HTTP itself: status
 * codes, headers, a session that is closed, a body that is not a valid JSON-RPC message. The JSON-RPC messages are
 * the types of the MCP SDK, written with the mapper of the SDK; nothing is a hand-built JSON text.
 */
public final class RawHttp {

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final String ACCEPTED_TYPES = "application/json, text/event-stream";

    /** One request header. */
    public record Header(String name, String value) {

        public static Header bearer(String token) {
            return new Header("Authorization", "Bearer " + token);
        }

        public static Header host(String value) {
            return new Header("Host", value);
        }

        public static Header origin(String value) {
            return new Header("Origin", value);
        }

        public static Header language(String value) {
            return new Header("Accept-Language", value);
        }

        public static Header session(String id) {
            return new Header(HttpHeaders.MCP_SESSION_ID, id);
        }
    }

    /** What the server answered. */
    public record Reply(int status, TestHttp.Headers headers, String body) {

        public Optional<String> header(String name) {
            return headers.firstValue(name);
        }

        /**
         * The JSON text of the answer: the body itself, or the {@code data} lines of an event stream (the server
         * answers a request with one event).
         */
        public String payload() {
            boolean stream = header("Content-Type").filter(type -> type.startsWith("text/event-stream")).isPresent();
            return stream ? body.lines().filter(line -> line.startsWith("data:"))
                    .map(line -> line.substring("data:".length()).strip()).collect(Collectors.joining("\n")) : body;
        }
    }

    private final TestHttp client = new TestHttp(TIMEOUT);
    private final String base;
    private final JsonMapper mapper;
    private final McpJsonMapper wire;
    private final Attester attester;

    /** A client that sends what it is given (no hook). */
    public RawHttp(int port, JsonMapper mapper) {
        this(port, mapper, Attester.none());
    }

    /** A client of the server of the context that signs the plain author of a write call like a hook (see {@link Attester}). */
    public RawHttp(int port, JsonMapper mapper, Attester attester) {
        this.base = "http://127.0.0.1:" + port;
        this.mapper = mapper;
        this.wire = new JacksonMcpJsonMapper(mapper);
        this.attester = attester;
    }

    // ------------------------------------------------------------------------------------------- the requests

    public Reply get(String path, Header... headers) {
        return send(request("GET", path, headers));
    }

    public Reply delete(String path, Header... headers) {
        return send(request("DELETE", path, headers));
    }

    /** POSTs the text as it is (a body that is not a valid message is the point of some cases). */
    public Reply postText(String path, String body, Header... headers) {
        return send(posted(path, headers).body(body));
    }

    /** POSTs the text with {@code Transfer-Encoding: chunked}, so without a {@code Content-Length}. */
    public Reply postChunkedText(String path, String body, Header... headers) {
        return send(posted(path, headers).chunkedBody(body));
    }

    /** The JSON text of a {@code tools/call} message, as {@link #callToolWithoutSession} writes it. */
    public String toolCallText(String tool, Object arguments) {
        try {
            return wire.writeValueAsString(new JSONRPCRequest(McpSchema.JSONRPC_VERSION,
                    McpSchema.METHOD_TOOLS_CALL, 2, callRequest(tool, arguments)));
        } catch (IOException failure) {
            throw new UncheckedIOException("the message cannot be written as JSON", failure);
        }
    }

    /** POSTs the SDK message written as JSON. */
    public Reply post(String path, Object message, Header... headers) {
        try {
            return postText(path, wire.writeValueAsString(message), headers);
        } catch (IOException failure) {
            throw new UncheckedIOException("the message cannot be written as JSON", failure);
        }
    }

    // ------------------------------------------------------------------------------------------- MCP messages

    /** {@code initialize} on {@code /mcp}. */
    public Reply initialize(Header... headers) {
        InitializeRequest params = InitializeRequest.builder(ProtocolVersions.MCP_2025_11_25,
                ClientCapabilities.builder().build(), Implementation.builder("raw-http-test", "1").build()).build();
        return post("/mcp", new JSONRPCRequest(McpSchema.JSONRPC_VERSION, McpSchema.METHOD_INITIALIZE, 1, params),
                headers);
    }

    /** {@code initialize} for its answer alone: the server is shared, so a session that this opens is ended again. */
    public Reply initializeOnly(Header... headers) {
        Reply reply = initialize(headers);
        reply.header(HttpHeaders.MCP_SESSION_ID).ifPresent(id -> delete("/mcp", withSession(id, headers)));
        return reply;
    }

    /** The result of an {@code initialize} answer. */
    public InitializeResult initializeResult(Reply reply) {
        return wire.convertValue(response(reply).result(), InitializeResult.class);
    }

    /** {@code notifications/initialized}, which completes the handshake of a session. */
    public Reply initialized(String sessionId, Header... headers) {
        return post("/mcp", new JSONRPCNotification(McpSchema.JSONRPC_VERSION,
                McpSchema.METHOD_NOTIFICATION_INITIALIZED, null), withSession(sessionId, headers));
    }

    /** {@code tools/call} in the session. */
    public Reply callTool(String sessionId, String tool, Object arguments, Header... headers) {
        CallToolRequest params = callRequest(tool, arguments);
        return post("/mcp", new JSONRPCRequest(McpSchema.JSONRPC_VERSION, McpSchema.METHOD_TOOLS_CALL, 2, params),
                withSession(sessionId, headers));
    }

    /** {@code tools/list} in the session. */
    public Reply listTools(String sessionId, Header... headers) {
        return post("/mcp", new JSONRPCRequest(McpSchema.JSONRPC_VERSION, McpSchema.METHOD_TOOLS_LIST, 3, null),
                withSession(sessionId, headers));
    }

    /** {@code tools/call} without a session, as the bearer filter and the size check see it first. */
    public Reply callToolWithoutSession(String tool, Object arguments, Header... headers) {
        CallToolRequest params = callRequest(tool, arguments);
        return post("/mcp", new JSONRPCRequest(McpSchema.JSONRPC_VERSION, McpSchema.METHOD_TOOLS_CALL, 2, params),
                headers);
    }

    /** Opens a session: initialize with the headers, then the initialized notification; returns its id. */
    public String openSession(Header... headers) {
        Reply reply = initialize(headers);
        String id = reply.header(HttpHeaders.MCP_SESSION_ID).orElseThrow();
        initialized(id, headers);
        return id;
    }

    /** The JSON-RPC response in an answer. */
    public JSONRPCResponse response(Reply reply) {
        try {
            return (JSONRPCResponse) McpSchema.deserializeJsonRpcMessage(wire, reply.payload());
        } catch (IOException failure) {
            throw new UncheckedIOException("the answer is not a JSON-RPC response: " + reply.body(), failure);
        }
    }

    /** The result of a {@code tools/call} answer. */
    public McpSchema.CallToolResult toolResult(Reply reply) {
        return wire.convertValue(response(reply).result(), McpSchema.CallToolResult.class);
    }

    private CallToolRequest callRequest(String tool, Object arguments) {
        return CallToolRequest.builder(tool)
                .arguments(wire, mapper.writeValueAsString(attester.stamp(tool, arguments))).build();
    }

    private static Header[] withSession(String sessionId, Header[] headers) {
        Header[] all = Arrays.copyOf(headers, headers.length + 1);
        all[headers.length] = Header.session(sessionId);
        return all;
    }

    // ------------------------------------------------------------------------------------------------ plumbing

    private TestHttp.Request posted(String path, Header[] headers) {
        TestHttp.Request request = request("POST", path, headers);
        return request.header("Content-Type", "application/json").header("Accept", ACCEPTED_TYPES);
    }

    private TestHttp.Request request(String method, String path, Header[] headers) {
        TestHttp.Request request = TestHttp.Request.of(method, URI.create(base + path));
        for (Header header : headers) {
            request = request.header(header.name(), header.value());
        }
        return request;
    }

    private Reply send(TestHttp.Request request) {
        return send(client, request);
    }

    /** Sends the request with the client and answers what came back; also the way of {@link BrowserHttp}. */
    static Reply send(TestHttp client, TestHttp.Request request) {
        try {
            TestHttp.Reply reply = client.send(request);
            return new Reply(reply.status(), reply.headers(), reply.text());
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for " + request.uri(), failure);
        }
    }
}
