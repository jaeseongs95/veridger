// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.HttpRequestHandler;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.client.ResourceAccessException;
import org.veridger.hook.WriteTool;
import org.veridger.hook.resident.CallMemory;
import org.veridger.hookclient.ResidentClient;
import org.veridger.hookclient.Wire;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;

/**
 * The MCP address of the agents of this PC ({@link ResidentClient#MCP_PATH}), which their light client sends to. A request goes on to the server with the token of the server,
 * and what the server answers is the answer of the request, as it comes: the tools, the notifications and the sessions are the
 * server's. The {@code _hostAttestation} of a call says who asks; the hook has signed it before the agent sent the call. The one
 * thing that this program adds is the two tools for the files of this PC ({@link FileTools}).
 *
 * <p>It has a servlet of its own ({@link McpConfiguration}) and is not a controller: when the answer of the server breaks off, the
 * one thing that tells the agent is a connection that ends too early. Spring MVC takes some of these failures for a client that has
 * gone and ends the answer in good order, and an error page would be added to the part that was sent.
 */
@Component
@Slf4j
@RequiredArgsConstructor
final class McpAddress implements HttpRequestHandler, ApplicationListener<ContextClosedEvent> {

    /** The methods of the MCP transport. */
    private static final List<String> METHODS =
            List.of(HttpMethod.GET.name(), HttpMethod.POST.name(), HttpMethod.DELETE.name());
    private static final int BUFFER_BYTES = 8192;

    private final ServerConnections connections;
    private final ServerCalls server;
    private final McpFailures failures;
    private final FileToolList fileToolList;
    /** Made for the first call of a file tool: most agents never make one. */
    private final ObjectProvider<FileTools> fileTools;
    private final JsonMapper mapper;
    /** The memory that the requests with a body share with the hook calls. */
    private final CallMemory memory;
    /** The answers to GET that are being passed on: streams of the server's own messages, which have no end of their own. */
    private final Set<InputStream> listening = ConcurrentHashMap.newKeySet();

    @Override
    public void handleRequest(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        if (!METHODS.contains(request.getMethod())) {
            throw new HttpRequestMethodNotSupportedException(request.getMethod(), METHODS);
        }
        long most = mostBytes(request);
        if (most == 0) {
            // a stream of events lasts for hours and needs no memory for a body
            forward(request, new byte[0], response);
            return;
        }
        if (most > Wire.MAX_REQUEST_BYTES) {
            response.setStatus(HttpStatus.CONTENT_TOO_LARGE.value());
            return;
        }
        int share = memory.shareOf(most);
        if (!memory.enter(share)) {
            LOG.warn("a request of an agent was refused, because other large calls hold the memory of the program");
            response.setStatus(HttpStatus.SERVICE_UNAVAILABLE.value());
            return;
        }
        try {
            byte[] message = request.getInputStream().readNBytes(Wire.MAX_REQUEST_BYTES + 1);
            if (message.length > Wire.MAX_REQUEST_BYTES) {
                response.setStatus(HttpStatus.CONTENT_TOO_LARGE.value());
            } else {
                forward(request, message, response);
            }
        } finally {
            memory.leave(share);
        }
    }

    /**
     * The most bytes that the body of the request can have, before it is read. The limit is the one of the hook calls
     * ({@link Wire#MAX_REQUEST_BYTES}): the hook cannot sign a larger call. A body in chunks declares no length and counts as the largest.
     */
    private static long mostBytes(HttpServletRequest request) {
        long declared = request.getContentLengthLong();
        if (declared >= 0) {
            return declared;
        }
        return request.getHeader(HttpHeaders.TRANSFER_ENCODING) == null ? 0 : Wire.MAX_REQUEST_BYTES;
    }

    /** The program ends: the calls get the time to finish, but a stream that only listens would use that time up for nothing. */
    @Override
    public void onApplicationEvent(ContextClosedEvent closed) {
        for (InputStream stream : listening) {
            try {
                stream.close();
            } catch (IOException failure) {
                LOG.debug("a stream of the server could not be closed", failure);
            }
        }
    }

    private void forward(HttpServletRequest request, byte[] message, HttpServletResponse response) throws IOException {
        Optional<ServerConnection> connection = connections.current();
        if (connection.isEmpty()) {
            failures.answer(McpFailures.Kind.NOT_CONNECTED, message, response);
            return;
        }
        AgentSession agent = new AgentSession(headers(request), connection.orElseThrow());
        JsonNode sent = read(message);
        Optional<WriteTool> fileTool = FileTools.called(sent);
        boolean lists = FileToolList.asked(sent);
        ClientHttpResponse answer;
        try {
            if (fileTool.isPresent()) {
                answer(fileTools.getObject().call(fileTool.orElseThrow(), sent, agent.unpacked()), response);
                return;
            }
            answer = server.send(HttpMethod.valueOf(request.getMethod()), lists ? agent.unpacked() : agent, message);
        } catch (NoToolAnswerException another) {
            answer = another.answer();
        } catch (ResourceAccessException noAnswer) {
            LOG.warn("no answer of the server: {}", NestedExceptionUtils.getMostSpecificCause(noAnswer).toString());
            failures.answer(McpFailures.Kind.of(noAnswer), message, response);
            return;
        }
        if (answer.getStatusCode().isSameCodeAs(HttpStatus.UNAUTHORIZED)) {
            answer.close();
            LOG.warn("the server refuses the saved token");
            failures.answer(McpFailures.Kind.SERVER_TOKEN_REFUSED, message, response);
            return;
        }
        if (lists && answer.getStatusCode().is2xxSuccessful()) {
            passList(answer, message, response);
        } else {
            pass(HttpMethod.GET.matches(request.getMethod()), answer, response);
        }
    }

    private static HttpHeaders headers(HttpServletRequest request) {
        HttpHeaders sent = new HttpHeaders();
        for (String name : Collections.list(request.getHeaderNames())) {
            sent.addAll(name, Collections.list(request.getHeaders(name)));
        }
        return sent;
    }

    /** The message of the agent; what is no JSON is for the server to refuse. */
    private JsonNode read(byte[] message) {
        try {
            return mapper.readTree(message);
        } catch (JacksonException noMessage) {
            LOG.debug("the request of an agent is no JSON", noMessage);
            return MissingNode.getInstance();
        }
    }

    /** An answer that this program gives itself. */
    private void answer(JsonNode message, HttpServletResponse response) throws IOException {
        byte[] body = mapper.writeValueAsBytes(message);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    /** Hands on the list of the tools with the ones of this program in it. */
    private void passList(ClientHttpResponse answer, byte[] message, HttpServletResponse response) throws IOException {
        HttpHeaders headers = ServerCalls.passedOn(answer.getHeaders());
        headers.remove(HttpHeaders.CONTENT_LENGTH);
        begin(answer, headers, response);
        try (InputStream in = answer.getBody()) {
            fileToolList.copy(headers.getContentType(), in, response.getOutputStream());
        } catch (IOException broken) {
            if (response.isCommitted()) {
                throw new ClientAbortException(broken);
            }
            // the agent has got nothing yet, so it can still be told why
            LOG.warn("the list of the tools broke off: {}", broken.toString());
            response.reset();
            failures.answer(McpFailures.Kind.SERVER_ANSWER_LOST, message, response);
        }
    }

    private static void begin(ClientHttpResponse answer, HttpHeaders headers, HttpServletResponse response) throws IOException {
        response.setStatus(answer.getStatusCode().value());
        headers.forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
    }

    /** Hands on each part of the answer when it comes: an answer can be a stream of events that lasts. */
    private void pass(boolean listens, ClientHttpResponse answer, HttpServletResponse response) throws IOException {
        begin(answer, ServerCalls.passedOn(answer.getHeaders()), response);
        // the body is closed and not the answer: that would read on to the end of a stream which the agent has left
        InputStream in = answer.getBody();
        if (listens) {
            listening.add(in);
        }
        try (in) {
            OutputStream out = response.getOutputStream();
            response.flushBuffer();
            byte[] buffer = new byte[BUFFER_BYTES];
            for (int count = in.read(buffer); count >= 0; count = in.read(buffer)) {
                out.write(buffer, 0, count);
                out.flush();
            }
        } catch (IOException broken) {
            // the failure for which Tomcat ends the connection and adds nothing to what was sent, whichever side has gone
            throw new ClientAbortException(broken);
        } finally {
            listening.remove(in);
        }
    }
}
