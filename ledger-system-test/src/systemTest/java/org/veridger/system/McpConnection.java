// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A connection to the MCP server of an installation, as the program of an agent opens it, and what the server answers on it. */
public record McpConnection(McpSyncClient client) implements AutoCloseable {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Duration TIMEOUT = Duration.ofSeconds(120);

    /** Opens the connection to the server at the address with this bearer token. */
    static McpConnection open(URI server, String bearer) {
        return open(server, Map.of("Authorization", "Bearer " + bearer), _ -> {
        });
    }

    /**
     * Opens the connection with these headers on every request; {@code toolsChange} is told the tools of the new list whenever the
     * server announces a change of them.
     */
    static McpConnection open(URI server, Map<String, String> headers, Consumer<List<Tool>> toolsChange) {
        var transport = HttpClientStreamableHttpTransport.builder(server.resolve("/").toString()).endpoint(server.getPath())
                .jsonMapper(new JacksonMcpJsonMapper(MAPPER))
                .addHttpRequestCustomizer((request, _, _, _, _) -> headers.forEach(request::header))
                .build();
        return open(transport, toolsChange);
    }

    /** Starts the MCP server of a program of this computer, as an agent does, and speaks with it over its standard streams. */
    static McpConnection ofCommand(Path java, List<String> options, Path jar, Map<String, String> environment) {
        ServerParameters command = ServerParameters.builder(java.toString()).args(Stream.concat(options.stream(),
                Stream.of("-jar", jar.toString(), "mcp")).toList()).env(environment).build();
        return open(new StdioClientTransport(command, new JacksonMcpJsonMapper(MAPPER)), _ -> {
        });
    }

    private static McpConnection open(McpClientTransport transport, Consumer<List<Tool>> toolsChange) {
        McpSyncClient client = McpClient.sync(transport).requestTimeout(TIMEOUT).initializationTimeout(TIMEOUT)
                .toolsChangeConsumer(toolsChange).build();
        client.initialize();
        return new McpConnection(client);
    }

    /** The tools that the server offers. */
    List<Tool> tools() {
        return client.listTools().tools();
    }

    /** Calls a tool with exactly this input, signed or not. */
    CallToolResult send(String tool, Object input) {
        return client.callTool(CallToolRequest.builder(tool)
                .arguments(new JacksonMcpJsonMapper(MAPPER), MAPPER.writeValueAsString(input)).build());
    }

    /** The answer of the server to a call, a refusal included; its form is the same for every tool. */
    public JsonNode envelope(String tool, Object input) {
        CallToolResult result = send(tool, input);
        JsonNode envelope = MAPPER.valueToTree(result.structuredContent());
        assertThat(envelope.path("ok").isBoolean()).as("%s answered %s", tool, result.content()).isTrue();
        assertThat(envelope.path("schemaVersion").asString()).isEqualTo("1.0.0");
        assertThat(envelope.has("error")).as("%s answered %s", tool, envelope).isEqualTo(!envelope.path("ok").asBoolean());
        assertThat(Boolean.TRUE.equals(result.isError())).as("%s is marked as %s", tool, envelope).isEqualTo(envelope.has("error"));
        return envelope;
    }

    /** The data of a call that has to succeed. */
    public JsonNode data(String tool, Object input) {
        JsonNode envelope = envelope(tool, input);
        assertThat(envelope.path("ok").asBoolean()).as("%s was refused: %s", tool, envelope).isTrue();
        return envelope.path("data");
    }

    /** The error code of a call that has to be refused. */
    public String refusal(String tool, Object input) {
        JsonNode envelope = envelope(tool, input);
        assertThat(envelope.path("ok").asBoolean()).as("%s has to be refused, and was done: %s", tool, envelope).isFalse();
        return envelope.path("error").path("code").asString();
    }

    @Override
    public void close() {
        client.close();
    }
}
