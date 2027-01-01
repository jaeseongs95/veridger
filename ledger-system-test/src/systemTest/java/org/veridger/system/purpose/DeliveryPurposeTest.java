// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.InstalledProduct;
import org.veridger.system.McpConnection;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A call that is sent again is carried out once, and one answer that is wrong does not end the program that serves every agent. */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.DELIVERY)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class DeliveryPurposeTest {

    private static final String SHOP = "delivery";
    private static final String MILESTONE = "Spring";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @AutoClose
    private final Ledger ledger;

    DeliveryPurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
        ledger.project(SHOP, Map.of("test_cases", "Y"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0133")
    @Test
    @DisplayName("an answer of the server that is too large to hold reaches the agent as an error, and the resident program that "
            + "every agent of the computer shares goes on serving")
    void anAnswerTooLargeIsRefusedAndTheSharedProgramGoesOn(@TempDir Path folder) throws Exception {
        // only a server that is not the product gives such an answer
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/mcp", DeliveryPurposeTest::answer);
        server.start();
        URI address = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/mcp");
        try (InstalledProduct.Computer computer = ledger.product().anotherComputer("delivery-pc");
                McpConnection agent = computer.connect(address)) {
            JsonNode download = computer.signed("claude", UUID.randomUUID().toString(), "artifact_download",
                    Map.of("attachmentId", UUID.randomUUID().toString(), "folder", folder.toRealPath().toString()));
            long serving = computer.residentProcess();

            assertThatThrownBy(() -> agent.envelope("artifact_download", download)).isInstanceOf(McpError.class);

            assertThat(agent.client().listTools().tools()).extracting(McpSchema.Tool::name)
                    .contains("artifact_upload", "artifact_download");
            assertThat(computer.residentProcess()).as("the program that served before").isEqualTo(serving);
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0134")
    @Test
    @DisplayName("an upload of results sent again gets the same answer and adds no run, whether the server carries it out by itself "
            + "from the start or only the call sent again asks for that")
    void aBackgroundJobSentAgainRunsOnce(@TempDir Path folder) throws Exception {
        Session agent = ledger.hooked(SHOP, Stream.concat(Ledger.WORK.stream(), Stream.of("test_sync", "test_upload")).toList());
        agent.batch(List.of(Session.operation("milestone", Map.of("project_id", SHOP, "name", MILESTONE, "create", true)))).data();
        String number = agent.does("ledger_test_case_save", Map.of("project_id", SHOP, "kind", "UNIT", "title", "The total is right",
                "purpose", "The customer pays what is owed", "milestones", List.of(MILESTONE), "reason", Session.REASON))
                .path("id").asString();
        JUnitProject.Reports reports = new JUnitProject(ledger.product(), folder.toRealPath()).run("""
                import org.junit.jupiter.api.Test;
                import org.veridger.adapter.junit5.VeridgerCase;
                import org.veridger.adapter.junit5.VeridgerKind;

                @VeridgerKind("UNIT")
                class CartTest {
                    @Test @VeridgerCase("%s") void passes() { }
                }
                """.formatted(number));
        FileSteps files = new FileSteps(ledger.product(), agent, SHOP);
        files.upload("ledger_test_sync", "tests-sync", reports.manifest(), Map.of("milestone", MILESTONE));

        Map<String, Object> call = files.background("ledger_test_results", "tests-upload", reports.results(),
                Map.of("milestone", MILESTONE, "run_key", "run-" + UUID.randomUUID()));
        JsonNode ended = files.done("ledger_test_results", call);

        assertThat(agent.does("ledger_test_results", call)).as("the same call once more").isEqualTo(ended);
        assertThat(agent.does("ledger_tests", Map.of("project", SHOP, "view", "runs", "milestone", MILESTONE)).findValues("run_no"))
                .hasSize(1);

        Map<String, Object> later = files.background("ledger_test_results", "tests-upload", reports.results(),
                Map.of("milestone", MILESTONE, "run_key", "run-" + UUID.randomUUID()));
        JsonNode atOnce = agent.does("ledger_test_results", Session.with(later, Map.of("background", false)));

        assertThat(agent.does("ledger_test_results", later)).as("the call that was answered at once, sent again").isEqualTo(atOnce);
        assertThat(agent.does("ledger_tests", Map.of("project", SHOP, "view", "runs", "milestone", MILESTONE)).findValues("run_no"))
                .hasSize(2);
    }

    /** The server that is not the product: it answers like an MCP server until a tool is called, and then with 17 mebibytes. */
    private static void answer(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            JsonNode message = JSON.readTree(exchange.getRequestBody().readAllBytes());
            if (!message.has("id")) {
                exchange.sendResponseHeaders(202, -1);
                return;
            }
            Object result = switch (message.path("method").asString("")) {
                case "initialize" -> Map.of("protocolVersion", message.path("params").path("protocolVersion").asString(),
                        "capabilities", Map.of("tools", Map.of()), "serverInfo", Map.of("name", "stand-in", "version", "1"));
                case "tools/list" -> Map.of("tools", List.of());
                case "tools/call" -> Map.of("content", List.of(Map.of("type", "text", "text", filler())));
                default -> Map.of();
            };
            byte[] body = JSON.writeValueAsBytes(Map.of("jsonrpc", "2.0", "id", message.path("id"), "result", result));
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        }
    }

    private static String filler() {
        byte[] bytes = new byte[17 << 20];
        Arrays.fill(bytes, (byte) 'x');
        return new String(bytes, StandardCharsets.US_ASCII);
    }
}
