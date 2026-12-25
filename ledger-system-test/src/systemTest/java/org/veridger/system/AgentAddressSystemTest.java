// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.system.purpose.Ledger;
import org.veridger.system.purpose.Session;
import org.veridger.system.purpose.SharedInstallation;
import tools.jackson.databind.JsonNode;

/** An agent that works through the resident program of its computer: it finds the same server as one that reaches it directly. */
@VeridgerKind("E2E")
@ExtendWith(SharedInstallation.class)
class AgentAddressSystemTest {

    private static final String PROJECT = "agentaddress";
    private static final String PROJECT_OF_ANSWERS = "agentanswers";
    private static final String PROJECT_OF_FILES = "agentfiles";
    private static final String SAVE = "ledger_issue_save";

    private final InstalledProduct product;

    AgentAddressSystemTest(InstalledProduct product) {
        this.product = product;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0119")
    @Test
    @DisplayName("an agent with the address and the header of connect sees the tools that the server itself gives and the two file tools after them, and its signed write is recorded with the session as the author")
    void anAgentWorksThroughTheResidentProgram() throws Exception {
        Session session;
        try (Ledger ledger = Ledger.of(product)) {
            ledger.project(PROJECT, Map.of());
            session = ledger.session(PROJECT, List.of("read", "issue_create"));
        }
        try (McpConnection agent = product.connectThroughTheHook();
                McpConnection direct = McpConnection.open(product.mcpAddress(), product.agentToken())) {
            List<Tool> ofTheServer = direct.client().listTools().tools();
            List<Tool> seen = agent.client().listTools().tools();
            assertThat(ofTheServer).isNotEmpty();
            assertThat(seen.subList(0, ofTheServer.size())).isEqualTo(ofTheServer);
            assertThat(seen.subList(ofTheServer.size(), seen.size())).extracting(Tool::name)
                    .containsExactly("artifact_upload", "artifact_download");

            JsonNode written = agent.data(SAVE, signed(session, SAVE, issue(PROJECT, "Written through the program")));

            assertThat(written.path("author").asString()).isEqualTo(session.vendor() + ":" + session.id());
            JsonNode read = direct.data("ledger_issue", signed(session, "ledger_issue", Map.of("id", written.path("id").asString())));
            assertThat(read.path("title").asString()).isEqualTo("Written through the program");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0121")
    @Test
    @DisplayName("a call over the address of the PC gets the answer that the server gives directly, a session without the permission gets the same refusal, and a write that is sent again with its operationKey is stored once")
    void theAnswersAreThoseOfTheServer() throws Exception {
        Session writer;
        Session reader;
        try (Ledger ledger = Ledger.of(product)) {
            ledger.project(PROJECT_OF_ANSWERS, Map.of());
            writer = ledger.session(PROJECT_OF_ANSWERS, List.of("read", "issue_create"));
            reader = ledger.session(PROJECT_OF_ANSWERS, List.of("read"));
        }
        try (McpConnection agent = product.connectThroughTheHook();
                McpConnection direct = McpConnection.open(product.mcpAddress(), product.agentToken())) {
            Map<String, Object> sent = issue(PROJECT_OF_ANSWERS, "Sent twice");
            JsonNode written = agent.envelope(SAVE, signed(writer, SAVE, sent));
            assertThat(written.path("ok").asBoolean()).as("%s", written).isTrue();
            assertThat(agent.envelope(SAVE, signed(writer, SAVE, sent))).as("the same write again").isEqualTo(written);

            Map<String, Object> all = Map.of("project", PROJECT_OF_ANSWERS);
            JsonNode listed = agent.envelope("ledger_issues", signed(writer, "ledger_issues", all));
            assertThat(listed.path("data").path("items").valueStream().map(item -> item.path("title").asString()))
                    .containsExactly("Sent twice");
            assertThat(listed).isEqualTo(direct.envelope("ledger_issues", signed(writer, "ledger_issues", all)));

            Map<String, Object> notPermitted = issue(PROJECT_OF_ANSWERS, "Not permitted");
            JsonNode refused = agent.envelope(SAVE, signed(reader, SAVE, notPermitted));
            assertThat(refused.path("error").path("code").asString()).isEqualTo("SESSION_NOT_GRANTED");
            assertThat(refused).isEqualTo(direct.envelope(SAVE, signed(reader, SAVE, notPermitted)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-0120")
    @Test
    @DisplayName("one call uploads the files of a session as a sealed attachment, the same call can be made again, and one call of the session brings the same bytes back into a folder")
    void anAgentMovesFilesWithOneCall(@TempDir Path work) throws Exception {
        Session session;
        try (Ledger ledger = Ledger.of(product)) {
            ledger.project(PROJECT_OF_FILES, Map.of());
            session = ledger.session(PROJECT_OF_FILES, List.of("read", "issue_create"));
        }
        // more than one chunk, and a name that is not ASCII
        byte[] large = new byte[300_000];
        new Random(1).nextBytes(large);
        Path first = Files.write(work.toRealPath().resolve("large.bin"), large);
        Path second = Files.writeString(first.resolveSibling("근거.md"), "evidence");
        Path folder = Files.createDirectory(first.resolveSibling("received"));
        try (McpConnection agent = product.connectThroughTheHook();
                McpConnection direct = McpConnection.open(product.mcpAddress(), product.agentToken())) {
            Map<String, Object> upload = Map.of("operationKey", UUID.randomUUID().toString(), "files",
                    List.of(first.toString(), second.toString()));

            JsonNode sealed = agent.data("artifact_upload", signed(session, "artifact_upload", upload));

            String attachment = sealed.path("attachmentId").asString();
            assertThat(sealed.path("files").valueStream().map(file -> file.path("fileName").asString()))
                    .containsExactly("large.bin", "근거.md");
            assertThat(agent.data("artifact_upload", signed(session, "artifact_upload", upload))).as("the same call again")
                    .isEqualTo(sealed);
            JsonNode status = direct.data("artifact_status", signed(session, "artifact_status",
                    Map.of("attachmentId", attachment)));
            assertThat(status.path("files")).isEqualTo(sealed.path("files"));

            JsonNode received = agent.data("artifact_download", signed(session, "artifact_download",
                    Map.of("attachmentId", attachment, "folder", folder.toString())));

            assertThat(received.path("files").valueStream().map(file -> file.path("path").asString()))
                    .containsExactly(folder.resolve("large.bin").toString(), folder.resolve("근거.md").toString());
            assertThat(folder.resolve("large.bin")).hasBinaryContent(large);
            assertThat(folder.resolve("근거.md")).hasContent("evidence");
        }
    }

    private JsonNode signed(Session session, String tool, Map<String, Object> input) {
        return product.signed(session.vendor(), session.id(), tool, input);
    }

    private static Map<String, Object> issue(String project, String title) {
        return Map.of("operationKey", UUID.randomUUID().toString(), "project_id", project, "title", title, "category", "ARC",
                "severity", "P2", "symptom", "The agent has no token of the server", "root_cause", "",
                "reason", "This step shows who wrote the issue");
    }
}
