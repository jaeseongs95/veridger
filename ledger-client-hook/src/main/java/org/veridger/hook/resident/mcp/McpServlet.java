// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Serial;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.ServletRegistration;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * The MCP address of the agents of this PC ({@link AgentAccess#PATH}). A request goes on to the server with the token of the server,
 * and what the server answers is the answer of the request, as it comes: the tools, the notifications and the sessions are the
 * server's. The {@code _hostAttestation} of a call says who asks; the hook has signed it before the agent sent the call.
 *
 * <p>A servlet of its own and not a controller: when the answer of the server breaks off, the one thing that tells the agent is a
 * connection that ends too early. Spring MVC takes some of these failures for a client that has gone and ends the answer in good
 * order, and an error page would be added to the part that was sent.
 */
@Component
@ServletRegistration(urlMappings = AgentAccess.PATH)
@Slf4j
@RequiredArgsConstructor
final class McpServlet extends HttpServlet implements ApplicationListener<ContextClosedEvent> {

    @Serial
    private static final long serialVersionUID = 1L;
    /** The headers of one connection (RFC 9110, 7.6.1), and those that this program answers for itself: they are not passed on. */
    private static final List<String> NOT_PASSED_ON = List.of(HttpHeaders.CONNECTION, "Keep-Alive", "Proxy-Connection",
            HttpHeaders.TRANSFER_ENCODING, HttpHeaders.TE, HttpHeaders.TRAILER, HttpHeaders.UPGRADE, HttpHeaders.EXPECT,
            HttpHeaders.PROXY_AUTHENTICATE, HttpHeaders.PROXY_AUTHORIZATION, HttpHeaders.AUTHORIZATION, HttpHeaders.HOST,
            HttpHeaders.COOKIE, HttpHeaders.SET_COOKIE);
    private static final int BUFFER_BYTES = 8192;

    private final transient ServerConnections connections;
    /** Made for the first request: a PC without a connection has no use for it. */
    private final transient ObjectProvider<RestClient> serverClient;
    private final transient McpFailures failures;
    /** The answers to GET that are being passed on: streams of the server's own messages, which have no end of their own. */
    private final transient Set<InputStream> listening = ConcurrentHashMap.newKeySet();

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
        forward(request, response);
    }

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        forward(request, response);
    }

    @Override
    protected void doDelete(HttpServletRequest request, HttpServletResponse response) throws IOException {
        forward(request, response);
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

    private void forward(HttpServletRequest request, HttpServletResponse response) throws IOException {
        // AgentAccess has let the request through, so there is a connection
        ServerConnection connection = connections.current().orElseThrow();
        byte[] message = request.getInputStream().readAllBytes();
        ClientHttpResponse answer;
        try {
            answer = send(request, message, connection);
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
        pass(HttpMethod.GET.matches(request.getMethod()), answer, response);
    }

    /** The answer of the server as soon as its headers are here; the caller reads and closes its body. */
    private ClientHttpResponse send(HttpServletRequest request, byte[] message, ServerConnection connection) {
        HttpHeaders sent = new HttpHeaders();
        for (String name : Collections.list(request.getHeaderNames())) {
            sent.addAll(name, Collections.list(request.getHeaders(name)));
        }
        RestClient.RequestBodySpec call = serverClient.getObject().method(HttpMethod.valueOf(request.getMethod()))
                .uri(connection.server()).headers(headers -> {
                    headers.addAll(passedOn(sent));
                    headers.setBearerAuth(connection.token());
                });
        if (message.length > 0) {
            call.body(message);
        }
        return call.exchangeForRequiredValue((_, answer) -> answer, false);
    }

    /** Hands on each part of the answer when it comes: an answer can be a stream of events that lasts. */
    private void pass(boolean listens, ClientHttpResponse answer, HttpServletResponse response) throws IOException {
        response.setStatus(answer.getStatusCode().value());
        passedOn(answer.getHeaders()).forEach((name, values) -> values.forEach(value -> response.addHeader(name, value)));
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

    /** The headers without those of the connection: the fixed ones, the ones it names itself, and the pseudo-headers of HTTP/2. */
    private static HttpHeaders passedOn(HttpHeaders headers) {
        Set<String> left = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        left.addAll(NOT_PASSED_ON);
        left.addAll(headers.getConnection());
        HttpHeaders passed = new HttpHeaders();
        headers.forEach((name, values) -> {
            if (!name.startsWith(":") && !left.contains(name)) {
                passed.addAll(name, values);
            }
        });
        return passed;
    }
}
