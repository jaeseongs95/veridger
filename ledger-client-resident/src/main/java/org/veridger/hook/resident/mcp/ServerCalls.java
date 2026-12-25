// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.veridger.hook.WriteTool;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.MissingNode;
import tools.jackson.databind.node.ObjectNode;

/** What goes from this program to the server: the requests of the agents, and the calls that a file tool makes for an agent. */
@Component
@RequiredArgsConstructor
class ServerCalls {

    /** The headers of one connection (RFC 9110, 7.6.1), and those that this program answers for itself: they are not passed on. */
    private static final List<String> NOT_PASSED_ON = List.of(HttpHeaders.CONNECTION, "Keep-Alive", "Proxy-Connection",
            HttpHeaders.TRANSFER_ENCODING, HttpHeaders.TE, HttpHeaders.TRAILER, HttpHeaders.UPGRADE, HttpHeaders.EXPECT,
            HttpHeaders.PROXY_AUTHENTICATE, HttpHeaders.PROXY_AUTHORIZATION, HttpHeaders.AUTHORIZATION, HttpHeaders.HOST,
            HttpHeaders.COOKIE, HttpHeaders.SET_COOKIE);

    /** Made for the first request: a PC without a connection has no use for it. */
    private final ObjectProvider<RestClient> serverClient;
    private final JsonMapper mapper;

    /** The answer of the server as soon as its headers are here; the caller reads and closes its body. */
    ClientHttpResponse send(HttpMethod method, AgentSession agent, byte[] message) {
        RestClient.RequestBodySpec call = serverClient.getObject().method(method)
                .uri(agent.connection().server()).headers(headers -> {
                    headers.addAll(passedOn(agent.headers()));
                    headers.setBearerAuth(agent.connection().token());
                });
        if (message.length > 0) {
            call.body(message);
        }
        return call.exchangeForRequiredValue((_, answer) -> answer, false);
    }

    /**
     * Calls a tool of the server in the MCP session of the agent and answers the JSON-RPC message with the result or the error.
     *
     * @throws NoToolAnswerException   if the server answered with a status that is no success, which the agent has to see
     * @throws ResourceAccessException if there is no answer
     */
    JsonNode call(AgentSession agent, WriteTool tool, ObjectNode signedArguments) throws IOException {
        // no number: the agent counts its own requests in the same session
        String id = UUID.randomUUID().toString();
        ClientHttpResponse answer = send(HttpMethod.POST, agent, mapper.writeValueAsBytes(Map.of("jsonrpc", "2.0", "id", id,
                "method", "tools/call", "params", Map.of("name", tool.canonicalName(), "arguments", signedArguments))));
        if (!answer.getStatusCode().is2xxSuccessful()) {
            throw new NoToolAnswerException(answer);
        }
        try (InputStream body = answer.getBody()) {
            return messageWith(id, answer.getHeaders().getContentType(), body);
        } catch (IOException broken) {
            throw new ResourceAccessException("the answer of the server broke off", broken);
        } catch (JacksonException noMessage) {
            throw new ResourceAccessException("the answer of the server is no message", new IOException(noMessage));
        }
    }

    /** The server may send messages of its own before the answer; they are about nothing that the agent has asked for. */
    private JsonNode messageWith(String id, @Nullable MediaType type, InputStream body) throws IOException {
        EventStream events = new EventStream(type, body);
        for (EventStream.Event event = events.next(); event != null; event = events.next()) {
            JsonNode message = event.data().isEmpty() ? MissingNode.getInstance() : mapper.readTree(event.data());
            if (Objects.equals(id, message.path("id").asString("")) && !message.has("method")) {
                return message;
            }
        }
        throw new IOException("the answer of the server has no result");
    }

    /** The headers without those of the connection: the fixed ones, the ones it names itself, and the pseudo-headers of HTTP/2. */
    static HttpHeaders passedOn(HttpHeaders headers) {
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
