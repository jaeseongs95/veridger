// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.veridger.testing.DirectoryLinks;
import tools.jackson.databind.JsonNode;

/** Secrets, keys and the files of a user stay where they are put, also where a folder link leads there. */
@VeridgerKind("E2E")
@ShowsPurpose(Purpose.CONFINEMENT)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(SharedInstallation.class)
class ConfinementPurposeTest {

    private static final String SHOP = "confinement";
    @AutoClose
    private final Ledger ledger;

    ConfinementPurposeTest(InstalledProduct product) {
        ledger = Ledger.of(product);
        ledger.project(SHOP, Map.of());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-NEWJ07")
    @Test
    @DisplayName("the server does not start with a key folder that leads, through a folder link, into the folder of the attachments")
    void aKeyFolderThatLeadsIntoTheAttachmentsIsNotServed(@TempDir Path folder) throws Exception {
        Path root = folder.toRealPath();
        Path store = Files.createDirectories(root.resolve("attachments"));
        Path keys = Files.createDirectories(store.resolve("keys"));
        Path link = root.resolve("keys-elsewhere");
        DirectoryLinks.createDirectoryLink(link, keys);

        InstalledProduct.Ended server = ledger.product().serverWith(Map.of("ledger.attachments.directory", store.toString(),
                "ledger.attachments.key-directory", link.toString()));

        assertThat(server.exit()).as("%s", server.log()).isNotZero();
        assertThat(server.log()).contains("ARTIFACT_STORAGE_UNSAFE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-E2E-NEWJ08")
    @Test
    @DisplayName("a download does not replace a file of the user, and an upload does not reach the keys of the hook through a "
            + "folder link")
    void aFileOfTheUserIsNeitherReplacedNorReadThroughALink(@TempDir Path folder) throws IOException {
        Session session = ledger.hooked(SHOP, List.of("read", "issue_create"));
        InstalledProduct.Computer computer = ledger.product().computer();
        Path root = folder.toRealPath();
        Path file = Files.writeString(root.resolve("notes.md"), "what was sent", StandardCharsets.UTF_8);
        Path received = Files.createDirectory(root.resolve("received"));
        Path own = Files.writeString(received.resolve("notes.md"), "what the user wrote", StandardCharsets.UTF_8);
        Path link = root.resolve("shared");
        DirectoryLinks.createDirectoryLink(link, computer.keys().toRealPath());
        Path key;
        try (Stream<Path> files = Files.walk(computer.keys())) {
            key = computer.keys().relativize(files.filter(Files::isRegularFile).findFirst().orElseThrow());
        }
        try (McpConnection agent = ledger.product().connectThroughTheHook()) {
            JsonNode sent = agent.data("artifact_upload", signed(computer, session, "artifact_upload",
                    Map.of("operationKey", UUID.randomUUID().toString(), "files", List.of(file.toString()))));

            assertThat(agent.refusal("artifact_download", signed(computer, session, "artifact_download",
                    Map.of("attachmentId", sent.path("attachmentId").asString(), "folder", received.toString()))))
                    .isEqualTo("ATTACHMENTS_FILE_INVALID");
            assertThat(own).hasContent("what the user wrote");

            assertThat(agent.refusal("artifact_upload", signed(computer, session, "artifact_upload",
                    Map.of("operationKey", UUID.randomUUID().toString(), "files", List.of(link.resolve(key).toString())))))
                    .isEqualTo("ATTACHMENTS_FILE_INVALID");
        }
    }

    private static JsonNode signed(InstalledProduct.Computer computer, Session session, String tool, Map<String, Object> input) {
        return computer.signed(session.vendor(), session.id(), tool, input);
    }
}
