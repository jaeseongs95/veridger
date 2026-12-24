// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.Chunk;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.MovableClock;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.SharedResources;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.veridger.testing.TestOwners;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The refusals and the page bounds of {@code artifact_download_chunk}, through the real MCP server: the signed download ticket
 * is the only credential of the tool, so a forged, foreign, expired or wrong-purpose ticket and a revoked author get an error
 * and not one byte of the file, and a page request outside the contract is refused or answered with an empty page, never with
 * data outside the file.
 */
@VeridgerKind("INT")
@McpServerTest
@Import(MovableClock.InTheContext.class)
@ResourceLock(SharedResources.SERVER_START)
class AttachmentDownloadChunkTest {

    private static final String TOOL = "artifact_download_chunk";
    private static final int CHUNK = AttachmentProperties.CHUNK_BYTES;
    private static final int TAIL = 10;
    private static final int LENGTH = CHUNK + TAIL;

    /** An uploaded file: its author, its attachment and its original bytes. */
    private record Stored(String author, String attachmentId, byte[] body) {
    }

    @AfterEach
    void putTheClockBack(@Autowired MovableClock clock) {
        clock.reset();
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

    /** The call is refused as VALIDATION_FAILED with exactly one issue, at {@code path}. */
    private static void invalidAt(McpSession session, Stored stored, Map<String, @Nullable Object> arguments, String path) {
        assertThat(refused(session, stored, arguments, "VALIDATION_FAILED").issues()).extracting(ToolError.Issue::path)
                .containsExactly(path);
    }

    /** The ticket with one claim replaced and its signature left as it was. */
    private static String withClaim(McpSession session, String ticket, String claim, Object value) {
        int split = ticket.indexOf('.');
        ObjectNode claims = (ObjectNode) session.mapper().readTree(
                Base64.getUrlDecoder().decode(ticket.substring(0, split)));
        claims.set(claim, session.mapper().valueToTree(value));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(session.mapper().writeValueAsBytes(claims))
                + ticket.substring(split);
    }

    /**
     * The ticket with the same claims and a signature of the same length and form that is not its signature: one bit of the
     * decoded signature is flipped. Replacing the last base64url character is no forgery: the last character of an unpadded
     * signature carries bits that the decoder drops, so for one signature in sixteen the replacement decodes to the very
     * same bytes and the ticket stays valid.
     */
    private static String withForgedSignature(String ticket) {
        int split = ticket.indexOf('.');
        byte[] signature = Base64.getUrlDecoder().decode(ticket.substring(split + 1));
        signature[signature.length - 1] ^= 1;
        return ticket.substring(0, split + 1) + Base64.getUrlEncoder().withoutPadding().encodeToString(signature);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0790")
    @Test
    @DisplayName("ATA-049 a forged signature differs from the real one in its decoded bytes, whatever the last character is")
    void aForgedSignatureIsAnotherSignature() {
        // 43 characters decode to 32 bytes; the last character holds 4 data bits and 2 dropped bits, so 'A' and 'B' are one
        // byte value: the replacement of the last character that this test used before is not a forgery
        String claims = "e30";
        String sameByte = claims + "." + "A".repeat(42) + "A";
        String lastCharacterReplaced = claims + "." + "A".repeat(42) + "B";
        assertThat(Base64.getUrlDecoder().decode(lastCharacterReplaced.substring(claims.length() + 1)))
                .isEqualTo(Base64.getUrlDecoder().decode(sameByte.substring(claims.length() + 1)));

        for (String last : List.of("A", "B", "g", "Q", "_", "-", "0")) {
            String ticket = claims + "." + "A".repeat(42) + last;
            String forged = withForgedSignature(ticket);
            assertThat(forged).hasSameSizeAs(ticket).startsWith(claims + ".");
            assertThat(Base64.getUrlDecoder().decode(forged.substring(claims.length() + 1)))
                    .as("the forged signature of %s", ticket)
                    .hasSameSizeAs(Base64.getUrlDecoder().decode(ticket.substring(claims.length() + 1)))
                    .isNotEqualTo(Base64.getUrlDecoder().decode(ticket.substring(claims.length() + 1)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0791")
    @Test
    @DisplayName("ATA-050 a tampered, truncated, malformed or re-claimed ticket is VALIDATION_FAILED at downloadTicket and returns no data")
    void aForgedTicketIsRefused(McpSession session, Scenario scenario) {
        Stored stored = upload(session, scenario, "dl-forged", 300);
        Stored other = upload(session, scenario, "dl-forged-other", 200);
        String ticket = ticketOf(session, stored);
        assertThat(page(session, ticket, 0, 16).size()).isEqualTo(16);

        int split = ticket.indexOf('.');
        List<String> forged = List.of(
                "tampered." + ticket,
                ticket + "aaaa",
                withForgedSignature(ticket),
                ticket.substring(0, split),
                ticket.substring(0, split) + ".",
                ticket.substring(split),
                "no-separator",
                "a".repeat(3000),
                withClaim(session, ticket, "attachmentId", other.attachmentId()),
                withClaim(session, ticket, "author", other.author()),
                withClaim(session, ticket, "seq", 1),
                withClaim(session, ticket, "expiry", Long.MAX_VALUE / 2),
                withClaim(session, ticket, "purpose", "upload"));
        for (String refused : forged) {
            invalidAt(session, stored, call(refused, 0, 16), "downloadTicket");
        }
        invalidAt(session, stored, call("", 0, 16), "downloadTicket");
        invalidAt(session, stored, call(null, 0, 16), "downloadTicket");
        assertThat(page(session, ticket, 0, 16).size()).isEqualTo(16);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0787")
    @Test
    @DisplayName("ATA-051 an upload ticket and the ticket of another kind are refused as download tickets")
    void aTicketOfAnotherPurposeIsRefused(McpSession session, Scenario scenario) {
        Stored stored = upload(session, scenario, "dl-purpose", 300);
        var begin = session.call("artifact_begin", Begin.of(UUID.randomUUID().toString(), "next.bin",
                "application/octet-stream", body(40, "next"), stored.author()));
        assertThat(begin.isError()).isFalse();
        String uploadTicket = session.mapper().valueToTree(begin.structuredContent()).path("data").path("files")
                .get(0).path("uploadTicket").asString();
        assertThat(uploadTicket).isNotBlank();

        invalidAt(session, stored, call(uploadTicket, 0, 16), "downloadTicket");
        invalidAt(session, stored, call(withClaim(session, uploadTicket, "purpose", "download"), 0, 16), "downloadTicket");
        // the host attestation of the hook is no ticket
        invalidAt(session, stored, call(stored.author(), 0, 16), "downloadTicket");
        invalidAt(session, stored, call(stored.attachmentId(), 0, 16), "downloadTicket");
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9630")
    @Test
    @DisplayName("ATA-053 a ticket is good for five minutes: pages come until then, VALIDATION_FAILED after, even with a longer expiry written into it")
    void anExpiredTicketIsRefused(McpSession session, Scenario scenario,
            @Autowired MovableClock clock) {
        Stored stored = upload(session, scenario, "dl-expired", 300);
        String ticket = ticketOf(session, stored);
        assertThat(page(session, ticket, 0, 16).size()).isEqualTo(16);

        // the calls that the hook signs are all made; the clock moves only for the unsigned ticket calls
        clock.advance(Duration.ofMinutes(4));
        assertThat(page(session, ticket, 0, 16).size()).isEqualTo(16);
        clock.advance(Duration.ofMinutes(2));
        invalidAt(session, stored, call(ticket, 0, 16), "downloadTicket");
        invalidAt(session, stored, call(withClaim(session, ticket, "expiry", Long.MAX_VALUE / 2), 0, 16), "downloadTicket");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0794")
    @Test
    @DisplayName("ATA-054 a revoked author is SESSION_NOT_GRANTED with the ticket still alive, and no data")
    void aRevokedAuthorIsRefused(McpSession session, Scenario scenario) {
        Stored stored = upload(session, scenario, "dl-revoked", 300);
        String ticket = ticketOf(session, stored);
        assertThat(Base64.getDecoder().decode(page(session, ticket, 0, 300).data())).isEqualTo(stored.body());

        scenario.bean(GrantService.class).revoke(new RevokeCommand(stored.author(), scenario.projectId(), null),
                TestOwners.OWNER);

        ToolError error = refused(session, stored, call(ticket, 0, 16), "SESSION_NOT_GRANTED");
        assertThat(error.details()).containsEntry("author", List.of(stored.author()));
        refused(session, stored, call(ticket, 0, null), "SESSION_NOT_GRANTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0792")
    @Test
    @DisplayName("ATA-055 maxBytes: 1 and 262144 are pages of that size, none means 262144; 0, negative, 262145 and a value that is no int are VALIDATION_FAILED at maxBytes")
    void theBoundsOfMaxBytes(McpSession session, Scenario scenario) {
        Stored stored = upload(session, scenario, "dl-max", LENGTH);
        String ticket = ticketOf(session, stored);

        AttachmentOutputs.DownloadChunk one = page(session, ticket, 0, 1);
        assertThat(one.size()).isOne();
        assertThat(Base64.getDecoder().decode(one.data())).isEqualTo(Arrays.copyOf(stored.body(), 1));
        assertThat(one.totalBytes()).isEqualTo(LENGTH);
        for (Object limit : new @Nullable Object[] {CHUNK, null}) {
            AttachmentOutputs.DownloadChunk full = page(session, ticket, 0, limit);
            assertThat(full.size()).isEqualTo(CHUNK);
            assertThat(full.offsetBytes()).isZero();
            assertThat(full.totalBytes()).isEqualTo(LENGTH);
            assertThat(Base64.getDecoder().decode(full.data())).isEqualTo(Arrays.copyOf(stored.body(), CHUNK));
        }
        for (Object refused : new Object[] {0, -1, CHUNK + 1, Integer.MIN_VALUE, 3_000_000_000L, "many"}) {
            invalidAt(session, stored, call(ticket, 0, refused), "maxBytes");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0795")
    @Test
    @DisplayName("ATA-056 offsetBytes: negative and missing are VALIDATION_FAILED at offsetBytes; the end of the file and past it are an empty page that names the total")
    void theBoundsOfOffsetBytes(McpSession session, Scenario scenario) {
        Stored stored = upload(session, scenario, "dl-offset", LENGTH);
        String ticket = ticketOf(session, stored);

        AttachmentOutputs.DownloadChunk last = page(session, ticket, LENGTH - 1, CHUNK);
        assertThat(last.size()).isOne();
        assertThat(Base64.getDecoder().decode(last.data())).isEqualTo(Arrays.copyOfRange(stored.body(), LENGTH - 1, LENGTH));
        AttachmentOutputs.DownloadChunk tail = page(session, ticket, CHUNK, CHUNK);
        assertThat(tail.size()).isEqualTo(TAIL);
        assertThat(Base64.getDecoder().decode(tail.data())).isEqualTo(Arrays.copyOfRange(stored.body(), CHUNK, LENGTH));
        for (long beyond : new long[] {LENGTH, LENGTH + 1L, 10L * CHUNK, Long.MAX_VALUE - 1, Long.MAX_VALUE}) {
            AttachmentOutputs.DownloadChunk empty = page(session, ticket, beyond, CHUNK);
            assertThat(empty.size()).as("page at %d", beyond).isZero();
            assertThat(empty.data()).isEmpty();
            assertThat(empty.offsetBytes()).isEqualTo(beyond);
            assertThat(empty.totalBytes()).isEqualTo(LENGTH);
            assertThat(empty.attachmentId()).isEqualTo(stored.attachmentId());
            assertThat(empty.fileName()).isEqualTo("evidence.bin");
            assertThat(empty.mediaType()).isEqualTo("application/octet-stream");
        }
        for (Object refused : new Object[] {-1, -1L * CHUNK, Long.MIN_VALUE, "start"}) {
            invalidAt(session, stored, call(ticket, refused, 16), "offsetBytes");
        }
        invalidAt(session, stored, call(ticket, null, 16), "offsetBytes");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0789")
    @Test
    @DisplayName("ATA-057 the pages that a client asks for in turn make up the original, and the first page past the end tells the total")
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
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0796")
    @Test
    @DisplayName("ATA-058 an argument the tool does not declare is VALIDATION_FAILED at that argument, with no data")
    void anUndeclaredArgumentIsRefused(McpSession session, Scenario scenario) {
        Stored stored = upload(session, scenario, "dl-unknown", 300);
        Map<String, @Nullable Object> arguments = call(ticketOf(session, stored), 0, 16);
        arguments.put("path", "/etc/passwd");

        invalidAt(session, stored, arguments, "path");
    }
}
