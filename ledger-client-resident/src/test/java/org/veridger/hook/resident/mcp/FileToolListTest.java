// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What becomes of the list of the tools on its way from the server to an agent. */
@VeridgerKind("UNIT")
class FileToolListTest {

    private static final String LAST_PAGE = "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":["
            + "{\"name\":\"first\",\"description\":\"[Veridger 1.2.3] One\",\"inputSchema\":{\"maximum\":1.50}},{\"name\":\"last\"}]}}";

    private final JsonMapper mapper = JsonMapper.builder().build();

    private String copied(MediaType type, String answer) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new FileToolList(mapper).copy(type, new ByteArrayInputStream(answer.getBytes(StandardCharsets.UTF_8)), out);
        return out.toString(StandardCharsets.UTF_8);
    }

    private void assertTheToolsWereAdded(String answer) {
        JsonNode message = mapper.readTree(answer);
        List<JsonNode> before = mapper.readTree(LAST_PAGE).path("result").path("tools").valueStream().toList();
        List<JsonNode> tools = message.path("result").path("tools").valueStream().toList();
        assertThat(tools).startsWith(before.toArray(JsonNode[]::new)).hasSize(before.size() + 2);
        assertThat(tools.subList(before.size(), tools.size())).extracting(tool -> tool.path("name").asString())
                .containsExactly("artifact_upload", "artifact_download");
        assertThat(tools.subList(before.size(), tools.size())).allSatisfy(tool -> {
            assertThat(tool.path("description").asString()).startsWith("[Veridger 1.2.3] Use this tool");
            assertThat(tool.path("inputSchema").path("properties").has("_hostAttestation")).isTrue();
        });
        assertThat(message.path("id").asInt()).isEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7908")
    @Test
    @DisplayName("the last page of the tools ends with the two file tools, once, with the marker of the descriptions of the server, and the tools of the server stay as they are")
    void theLastPageGetsTheFileTools() throws IOException {
        assertTheToolsWereAdded(copied(MediaType.APPLICATION_JSON, LAST_PAGE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7909")
    @Test
    @DisplayName("in a stream of events only the event with the tools changes, and it keeps its other fields")
    void theEventWithTheToolsGetsTheFileTools() throws IOException {
        String notice = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/message\"}\n\n";

        String copied = copied(MediaType.parseMediaType("text/event-stream;charset=UTF-8"),
                ": alive\n\n" + notice + "id: 9\nevent: message\ndata: " + LAST_PAGE + "\n\n");

        assertThat(copied).startsWith(": alive\n\n" + notice + "id: 9\nevent: message\ndata: {").endsWith("}\n\n");
        assertTheToolsWereAdded(copied.substring(copied.lastIndexOf("data: ") + "data: ".length()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7910")
    @ParameterizedTest
    @ValueSource(strings = {
            "{\"jsonrpc\":\"2.0\",\"id\":3,\"result\":{\"tools\":[{\"name\":\"first\"}],\"nextCursor\":\"2\"}}",
            "{\"jsonrpc\":\"2.0\", \"id\":3, \"error\":{\"code\":-32602, \"message\":\"Invalid cursor\"}}",
            "no message"})
    @DisplayName("a page that names a next one, an error and what is no message come through as they are")
    void everythingElseStays(String answer) throws IOException {
        assertThat(copied(MediaType.APPLICATION_JSON, answer)).isEqualTo(answer);
    }
}
