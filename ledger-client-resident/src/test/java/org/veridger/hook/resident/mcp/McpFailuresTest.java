// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.client.ResourceAccessException;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The answer that the program gives itself, when there is none from the server. */
@VeridgerKind("UNIT")
class McpFailuresTest {

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final McpFailures failures = new McpFailures(mapper);

    private MockHttpServletResponse answerTo(String message) throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        failures.answer(McpFailures.Kind.SERVER_UNREACHABLE, message.getBytes(StandardCharsets.UTF_8), response);
        return response;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7903")
    @ParameterizedTest
    @ValueSource(strings = {"7", "\"call-7\""})
    @DisplayName("a JSON-RPC request without an answer of the server gets a JSON-RPC error with its own id, a number or a text, that names the failure")
    void aRequestGetsAnErrorWithItsId(String id) throws IOException {
        MockHttpServletResponse response = answerTo("{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"tools/call\"}");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("application/json");
        JsonNode body = mapper.readTree(response.getContentAsByteArray());
        assertThat(body.path("jsonrpc").asString()).isEqualTo("2.0");
        assertThat(body.path("id")).isEqualTo(mapper.readTree(id));
        assertThat(body.path("error").path("code").isInt()).isTrue();
        assertThat(body.path("error").path("message").asString()).startsWith("SERVER_UNREACHABLE: ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7904")
    @ParameterizedTest
    @ValueSource(strings = {"{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}",
            "{\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{}}", "{\"jsonrpc\":\"2.0\",\"id\":null,\"method\":\"tools/call\"}", "[]", "", "{"})
    @DisplayName("a message that waits for no JSON-RPC answer (a notification, an answer of the agent, no message) gets the status 502 without a body")
    void anythingElseGetsAStatus(String message) throws IOException {
        MockHttpServletResponse response = answerTo(message);

        assertThat(response.getStatus()).isEqualTo(502);
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    static Stream<Arguments> failuresOfTheConnection() {
        return Stream.of(
                Arguments.argumentSet("no connection", new ConnectException(), McpFailures.Kind.SERVER_UNREACHABLE),
                Arguments.argumentSet("no trust in the certificate", new SSLHandshakeException("unknown"),
                        McpFailures.Kind.SERVER_UNREACHABLE),
                Arguments.argumentSet("the cause of another failure", new IOException(new ConnectException()),
                        McpFailures.Kind.SERVER_UNREACHABLE),
                Arguments.argumentSet("the end of the connection", new EOFException(), McpFailures.Kind.SERVER_ANSWER_LOST));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7905")
    @ParameterizedTest
    @MethodSource("failuresOfTheConnection")
    @DisplayName("only a failure before the request was sent counts as unreachable; after any other one the server may have done the call")
    void onlyAFailureBeforeTheRequestIsUnreachable(IOException failure, McpFailures.Kind kind) {
        assertThat(McpFailures.Kind.of(new ResourceAccessException("no answer", failure))).isEqualTo(kind);
    }
}
