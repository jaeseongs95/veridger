// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.ConnectException;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLHandshakeException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The answer to a request that has none from the server. A JSON-RPC request gets a JSON-RPC error, whose message the agent reads:
 * it tells apart what was never sent, what was sent without an answer, and a token that the server does not take. A refusal of a
 * call never comes from here; it is the answer of the server.
 */
@Component
@RequiredArgsConstructor
class McpFailures {

    /** The code of the errors of an implementation in JSON-RPC 2.0. */
    private static final int SERVER_ERROR = -32000;

    private final JsonMapper mapper;

    /** Why there is no answer of the server, with the words for the agent. */
    enum Kind {
        /** This PC has no server. */
        NOT_CONNECTED("This PC is connected with no Veridger server. The owner of the PC has to run the command connect."),
        /** The request was not sent. */
        SERVER_UNREACHABLE("The Veridger server cannot be reached, and nothing was sent to it. Send the call again when the server "
                + "is back."),
        /** The request was sent, and the server may have carried it out. */
        SERVER_ANSWER_LOST("The call was sent to the Veridger server, but no answer came back. Send the same call again with the same "
                + "operationKey: a write that was done already is not done twice."),
        /** The server does not accept the token of this PC. */
        SERVER_TOKEN_REFUSED("The Veridger server refuses the token that this PC has saved. The owner of the PC has to run the command "
                + "connect again with the current token.");

        private final String message;

        Kind(String message) {
            this.message = message;
        }

        /** What this failure of the connection means for the request. */
        static Kind of(ResourceAccessException failure) {
            for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConnectException || cause instanceof SSLHandshakeException) {
                    return SERVER_UNREACHABLE;
                }
            }
            return SERVER_ANSWER_LOST;
        }
    }

    /** Answers the request whose body this is. Anything but a JSON-RPC request (a notification, no message at all) gets the status 502. */
    void answer(Kind kind, byte[] message, HttpServletResponse response) throws IOException {
        Optional<JsonNode> id = requestId(message);
        if (id.isEmpty()) {
            response.setStatus(HttpStatus.BAD_GATEWAY.value());
            return;
        }
        byte[] body = mapper.writeValueAsBytes(Map.of("jsonrpc", "2.0", "id", id.orElseThrow(),
                "error", Map.of("code", SERVER_ERROR, "message", kind + ": " + kind.message)));
        response.setStatus(HttpStatus.OK.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    /** The id of a JSON-RPC request. An answer of the agent to the server has an id too, but no method. */
    private Optional<JsonNode> requestId(byte[] message) {
        try {
            JsonNode sent = mapper.readTree(message);
            JsonNode id = sent.path("id");
            return sent.has("method") && (id.isString() || id.isNumber()) ? Optional.of(id) : Optional.empty();
        } catch (JacksonException noMessage) {
            return Optional.empty();
        }
    }
}
