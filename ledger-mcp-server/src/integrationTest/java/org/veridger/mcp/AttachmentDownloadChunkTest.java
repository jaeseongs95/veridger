// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.Chunk;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.springframework.beans.factory.annotation.Autowired;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;

/**
 * The refusals and the page bounds of {@code artifact_download_chunk}, through the real MCP server: the signed download ticket
 * is the only credential of the tool, so a ticket that is none and one whose author may not read the file get an error and not one
 * byte of the file, and the pages that a client asks for in turn make up the original.
 */
@VeridgerKind("INT")
@McpServerTest
class AttachmentDownloadChunkTest {

    private static final String TOOL = "artifact_download_chunk";
    private static final int CHUNK = AttachmentProperties.CHUNK_BYTES;
    private static final int TAIL = 10;
    private static final int LENGTH = CHUNK + TAIL;

    /** An uploaded file: its author, its attachment and its original bytes. */
    private record Stored(String author, String attachmentId, byte[] body) {
    }

    private static byte[] body(int length, String label) {
        StringBuilder text = new StringBuilder(length + 64);
        for (int line = 0; text.length() < length; line++) {
            text.append(label).append(' ').append(line).append(": evidence of the download\n");
        }
        return text.substring(0, length).getBytes(StandardCharsets.UTF_8);
    }

    private static Stored upload(McpSession session, Scenario scenario, String label, int length) {
        String author = scenario.actorWith(label, "issue");
        byte[] body = body(length, label);
        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of(UUID.randomUUID().toString(), "evidence.bin", "application/octet-stream", body, author),
                AttachmentOutputs.Begun.class);
        String uploadId = begun.files().getFirst().uploadId();
        for (int number = 0; number * CHUNK < body.length; number++) {
            int from = number * CHUNK;
            session.ok("artifact_chunk", Chunk.of(uploadId, number,
                    Arrays.copyOfRange(body, from, Math.min(body.length, from + CHUNK)), author),
                    AttachmentOutputs.Received.class);
        }
        session.ok("artifact_finish", new Finish(begun.attachmentId(), author), AttachmentOutputs.Finished.class);
        return new Stored(author, begun.attachmentId(), body);
    }

    private static String ticketOf(McpSession session, Stored stored) {
        return session.ok("artifact_read", Read.of(stored.attachmentId(), stored.author()),
                AttachmentOutputs.Download.class).downloadTicket();
    }

    private static Map<String, @Nullable Object> call(@Nullable String ticket, @Nullable Object offsetBytes,
            @Nullable Object maxBytes) {
        Map<String, @Nullable Object> arguments = new LinkedHashMap<>();
        arguments.put("downloadTicket", ticket);
        arguments.put("offsetBytes", offsetBytes);
        if (maxBytes != null) {
            arguments.put("maxBytes", maxBytes);
        }
        return arguments;
    }

    private static AttachmentOutputs.DownloadChunk page(McpSession session, String ticket, Object offsetBytes,
            @Nullable Object maxBytes) {
        return session.ok(TOOL, call(ticket, offsetBytes, maxBytes), AttachmentOutputs.DownloadChunk.class);
    }

    /**
     * The call has to fail with the code, and nothing of the file or of the ticket may be in the result: the structured
     * result has no data member and the text of the result holds neither the base64 of the start of the file nor the ticket.
     */
    private static ToolError refused(McpSession session, Stored stored, Map<String, @Nullable Object> arguments, String code) {
        CallToolResult result = session.callUnsigned(TOOL, arguments);
        assertThat(result.isError()).as("%s must be refused with %s", arguments, code).isTrue();
        ToolError error = session.error(result);
        assertThat(error.code()).isEqualTo(code);
        JsonNode wire = session.mapper().valueToTree(result.structuredContent());
        assertThat(wire.path("data").isObject()).as("the data member of %s", wire).isFalse();
        String everything = McpSession.text(result) + wire;
        assertThat(everything).doesNotContain(Base64.getEncoder().encodeToString(Arrays.copyOf(stored.body(), 48)));
        if (arguments.get("downloadTicket") instanceof String ticket && ticket.length() > 16) {
            assertThat(everything).doesNotContain(ticket);
        }
        return error;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0791")
    @Test
    @DisplayName("ATA-050 / ATA-051 a ticket that this server did not sign and a ticket for an upload are VALIDATION_FAILED at downloadTicket and return no data")
    void aTicketThatIsNoDownloadTicketIsRefused(McpSession session, Scenario scenario) {
        Stored stored = upload(session, scenario, "dl-forged", 300);
        String uploadTicket = session.ok("artifact_begin", Begin.of(UUID.randomUUID().toString(), "next.bin",
                "application/octet-stream", body(40, "next"), stored.author()), AttachmentOutputs.Begun.class)
                .files().getFirst().uploadTicket();

        for (String refused : List.of("tampered." + ticketOf(session, stored), uploadTicket)) {
            assertThat(refused(session, stored, call(refused, 0, 16), "VALIDATION_FAILED").issues())
                    .extracting(ToolError.Issue::path).containsExactly("downloadTicket");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0788")
    @Test
    @DisplayName("ATA-052 a signed ticket for an attachment the reader may not read, one that does not exist or a file that is not there is ARTIFACT_NOT_FOUND")
    void aTicketForAnotherAttachmentIsRefused(McpSession session, Scenario scenario,
            @Autowired AttachmentDownloadTickets tickets) {
        Stored mine = upload(session, scenario, "dl-mine", 300);
        Stored theirs = upload(session, scenario, "dl-theirs", 200);
        String missing = UUID.randomUUID().toString();

        // the tickets are well signed (by the key of this server), so it is the grant of the author that decides
        for (var foreign : List.of(
                tickets.issue(mine.author(), theirs.attachmentId(), 0),
                tickets.issue(theirs.author(), mine.attachmentId(), 0),
                tickets.issue(mine.author(), missing, 0),
                tickets.issue(mine.author(), "not-an-id", 0),
                tickets.issue(mine.author(), mine.attachmentId(), 1),
                tickets.issue(mine.author(), mine.attachmentId(), -1))) {
            refused(session, mine, call(foreign.value(), 0, 16), "ARTIFACT_NOT_FOUND");
        }
        // and each ticket of the tools opens its own file and no other
        AttachmentOutputs.DownloadChunk own = page(session, ticketOf(session, mine), 0, 16);
        AttachmentOutputs.DownloadChunk foreign = page(session, ticketOf(session, theirs), 0, 16);
        assertThat(own.attachmentId()).isEqualTo(mine.attachmentId());
        assertThat(Base64.getDecoder().decode(own.data())).isEqualTo(Arrays.copyOf(mine.body(), 16));
        assertThat(foreign.attachmentId()).isEqualTo(theirs.attachmentId());
        assertThat(Base64.getDecoder().decode(foreign.data())).isEqualTo(Arrays.copyOf(theirs.body(), 16));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0789")
    @Test
    @DisplayName("ATA-057 the pages that a client asks for in turn make up the original, the first page past the end tells the total, and a page is a whole chunk when no maxBytes is given")
    void thePagesMakeUpTheOriginal(McpSession session, Scenario scenario) {
        Stored stored = upload(session, scenario, "dl-pages", LENGTH);
        String ticket = ticketOf(session, stored);
        ByteArrayOutputStream joined = new ByteArrayOutputStream();

        long offset = 0;
        AttachmentOutputs.DownloadChunk page = page(session, ticket, offset, 100_000);
        while (page.size() > 0) {
            assertThat(page.offsetBytes()).isEqualTo(offset);
            joined.writeBytes(Base64.getDecoder().decode(page.data()));
            offset += page.size();
            page = page(session, ticket, offset, 100_000);
        }

        assertThat(offset).isEqualTo(page.totalBytes()).isEqualTo(LENGTH);
        assertThat(joined.toByteArray()).isEqualTo(stored.body());
        assertThat(AttachmentCalls.sha256(joined.toByteArray())).isEqualTo(AttachmentCalls.sha256(stored.body()));
        assertThat(page(session, ticket, 0, null).size()).as("a page without maxBytes").isEqualTo(CHUNK);
        assertThat(page(session, ticket, Long.MAX_VALUE, CHUNK).size()).as("a page far past the end").isZero();
    }
}
