// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import java.net.http.HttpClient;
import org.veridger.client.HttpConnections;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
import org.veridger.domain.value.Sha256;
import tools.jackson.databind.json.JsonMapper;

/**
 * The transfers as another program uses them: which server they go to, and what a failure says. The transfer itself is that of the
 * commands, whose tests are {@link UploadClientBoundaryTest} and {@code AttachmentsDownloadCommandTest}.
 */
@VeridgerKind("INT")
class AttachmentTransfersTest {

    private static final byte[] CONTENT = "content".getBytes(StandardCharsets.UTF_8);
    private static final String TICKET = "download-ticket.signature";

    @TempDir
    Path folder;

    private final JsonMapper mapper = JsonMapper.builder().build();
    private final AnnotationConfigApplicationContext program = new AnnotationConfigApplicationContext();
    private AttachmentTransfers transfers;

    /** As a program that is no command line takes them: its mapper and its HTTP client with the configuration of the transfers. */
    @BeforeEach
    void takeTheTransfers() {
        program.registerBean(JsonMapper.class, () -> mapper);
        program.registerBean(HttpClient.class, HttpConnections::clientOfThisProcess);
        program.register(TransferConfiguration.class);
        program.refresh();
        transfers = program.getBean(AttachmentTransfers.class);
    }

    @AfterEach
    void close() {
        program.close();
    }

    private String read(Map<String, String> more) {
        Map<String, Object> data = new HashMap<>(more);
        data.putAll(Map.of("size", CONTENT.length, "sha256", Sha256.ofBytes(CONTENT).hex(), "downloadTicket", TICKET));
        return mapper.writeValueAsString(data);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10163")
    @Test
    @DisplayName("a transfer goes to the address that the server gave for it, else to the MCP address that the caller names")
    void theAddressOfTheServerGoesFirst() throws Exception {
        try (TransferTestServer given = TransferTestServer.start(_ -> Reply.of(200, CONTENT));
                TransferTestServer named = TransferTestServer.start(_ -> Reply.of(200, CONTENT))) {
            URI server = URI.create(named.url() + "/mcp");

            transfers.receive(read(Map.of("transferUrl", given.url())), folder.resolve("first"), server);
            assertThat(named.requests()).isEmpty();
            transfers.receive(read(Map.of()), folder.resolve("second"), server);

            assertThat(given.requests()).hasSize(1);
            assertThat(named.requests()).hasSize(1);
            assertThat(folder.resolve("second")).hasBinaryContent(CONTENT);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10164")
    @ParameterizedTest
    @CsvSource({"403, ATTACHMENTS_TRANSFER_REFUSED", "500, ATTACHMENTS_TRANSFER_FAILED", "200, ATTACHMENTS_FILE_INVALID"})
    @DisplayName("a failure names its code and its reason, but neither the ticket nor the address of the server")
    void aFailureNamesNoSecret(int status, String code) throws Exception {
        try (TransferTestServer server = TransferTestServer.start(_ -> Reply.of(status, new byte[0]))) {
            TransferException failure = catchThrowableOfType(TransferException.class,
                    () -> transfers.receive(read(Map.of()), folder.resolve("file"), URI.create(server.url())));

            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure).hasMessageNotContainingAny(TICKET, URI.create(server.url()).getAuthority());
        }
    }
}
