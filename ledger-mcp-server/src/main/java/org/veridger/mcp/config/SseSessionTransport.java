// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import java.io.IOException;
import java.util.concurrent.locks.ReentrantLock;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerTransport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.web.servlet.function.ServerResponse;
import reactor.core.publisher.Mono;

/** One server-sent event stream of a session: the messages are written one at a time, and none after the stream has ended. */
@Slf4j
@RequiredArgsConstructor
final class SseSessionTransport implements McpStreamableServerTransport {

    private final McpJsonMapper jsonMapper;
    private final String sessionId;
    private final ServerResponse.SseBuilder sseBuilder;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean closed;

    @Override
    public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message) {
        return sendMessage(message, null);
    }

    @Override
    public Mono<Void> sendMessage(McpSchema.JSONRPCMessage message, @Nullable String messageId) {
        return Mono.fromRunnable(() -> {
            if (closed) {
                throw streamClosed();
            }
            lock.lock();
            try {
                if (closed) {
                    throw streamClosed();
                }
                write(message, messageId);
            } finally {
                lock.unlock();
            }
        });
    }

    private IllegalStateException streamClosed() {
        return new IllegalStateException("SSE stream already closed for session " + redactedSessionId());
    }

    private String redactedSessionId() {
        return BoundedStreamableServerTransportProvider.redactSessionId(sessionId);
    }

    private void write(McpSchema.JSONRPCMessage message, @Nullable String messageId) {
        try {
            String json = jsonMapper.writeValueAsString(message);
            if (messageId != null) {
                sseBuilder.id(messageId).event(BoundedStreamableServerTransportProvider.MESSAGE_EVENT_TYPE).data(json);
            } else {
                sseBuilder.event(BoundedStreamableServerTransportProvider.MESSAGE_EVENT_TYPE).data(json);
            }
        } catch (IOException | IllegalStateException writeFailure) {
            // a container that has ended the response itself refuses the write with an IllegalStateException
            closed = true;
            throw new IllegalStateException("Failed to write SSE event for session " + redactedSessionId(), writeFailure);
        }
    }

    void sendError(Object rpcId, McpError error) {
        McpSchema.JSONRPCResponse.JSONRPCError rpcError = error.getJsonRpcError() != null
                ? error.getJsonRpcError()
                : new McpSchema.JSONRPCResponse.JSONRPCError(McpSchema.ErrorCodes.INTERNAL_ERROR,
                        "Internal error", null);
        McpSchema.JSONRPCResponse response = new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION, rpcId,
                null, rpcError);
        try {
            sendMessage(response).block();
        } catch (IllegalStateException closed) {
            LOG.debug("could not send MCP error frame to closed SSE stream {}", redactedSessionId(), closed);
        }
    }

    @Override
    public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
        return jsonMapper.convertValue(data, typeRef);
    }

    @Override
    public Mono<Void> closeGracefully() {
        return Mono.fromRunnable(this::close);
    }

    @Override
    public void close() {
        lock.lock();
        try {
            if (!closed) {
                closed = true;
                sseBuilder.complete();
            }
        } finally {
            lock.unlock();
        }
    }

    void markClosed() {
        closed = true;
    }
}
