// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.attestation.ArgumentsDigest;
import org.veridger.domain.rule.ToolContract;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.Chunk;
import org.veridger.mcp.support.AttachmentCalls.Finish;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.AttachmentCalls.Status;
import org.veridger.mcp.support.KeyRing;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.upload.AttachmentDownloadTickets;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ATA-018: the five attachment tools go through the write gate of the ledger like the write tools. A call without an attestation, a
 * call signed with a key that the owner closed, and a call of an author without a live grant are each refused with the token of the
 * gate, and nothing is written: no row of the uploads or the attachments and no file in the attachment directory.
 */
@VeridgerKind("INT")
@McpServerTest
@Isolated("compares every attachment row and every file of the server that the test classes share")
class AttachmentGateTest {

    private static final String ID = "00000000-0000-0000-0000-000000000001";
    private static final byte[] BODY = "a body that is never stored".getBytes(StandardCharsets.UTF_8);

    /** The call of each tool, as a function of the attestation of the call (null leaves it out). */
    private static final Map<String, Function<@Nullable String, Object>> CALLS = Map.of(
            "artifact_begin", author -> Begin.of("gate-key", "a.txt", "text/plain", BODY, author),
            "artifact_chunk", author -> Chunk.of(ID, 0, BODY, author),
            "artifact_finish", author -> new Finish(ID, author),
            "artifact_status", author -> Status.ofUpload(ID, author),
            "artifact_read", author -> Read.of(ID, author));

    private static List<String> hostRequiredTools() {
        return List.of("artifact_begin", "artifact_finish", "artifact_read");
    }

    private static long rows(DataSource dataSource) {
        return JdbcClient.create(dataSource)
                .sql("SELECT (SELECT COUNT(*) FROM upload_staging) + (SELECT COUNT(*) FROM attachment)")
                .query(Long.class).single();
    }

    private static List<Path> files(Environment environment) {
        try (Stream<Path> walk = Files.walk(Path.of(environment.getRequiredProperty(
                McpTestSettings.ATTACHMENTS_DIRECTORY)))) {
            return walk.filter(Files::isRegularFile).sorted().toList();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Runs the call, which the gate has to refuse with the code, and checks that it left no row and no file. */
    private static void refused(McpSession session, DataSource dataSource, Environment environment, String tool,
            @Nullable String attestation, boolean signed, String code) {
        long rowsBefore = rows(dataSource);
        List<Path> filesBefore = files(environment);
        Object call = CALLS.get(tool).apply(attestation);

        CallToolResult result = signed ? session.call(tool, call) : session.callUnsigned(tool, call);

        assertThat(result.isError()).as("%s must be refused with %s", tool, code).isTrue();
        ToolError error = session.error(result);
        assertThat(error.code()).isEqualTo(code);
        assertThat(rows(dataSource)).as("rows after %s", tool).isEqualTo(rowsBefore);
        assertThat(files(environment)).as("files after %s", tool).isEqualTo(filesBefore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9631")
    @ParameterizedTest(name = "{0}")
    @MethodSource("hostRequiredTools")
    @DisplayName("ATA-018: without a host attestation the session-bound tools are HOST_ATTESTATION_REQUIRED; no row, no file")
    void noAttestation(String tool, McpSession session, @Autowired DataSource dataSource,
            @Autowired Environment environment) {
        refused(session, dataSource, environment, tool, null, false, "HOST_ATTESTATION_REQUIRED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9632")
    @Test
    @DisplayName("ATA-018: without a host attestation, artifact_status by attachmentId is HOST_ATTESTATION_REQUIRED while uploadId capability tools refuse unknown ids")
    void uploadCapabilityWithoutAttestation(McpSession session, @Autowired DataSource dataSource,
            @Autowired Environment environment) {
        long rowsBefore = rows(dataSource);
        List<Path> filesBefore = files(environment);

        CallToolResult attStatus = session.callUnsigned("artifact_status", Status.ofAttachment(ID, null));
        assertThat(attStatus.isError()).isTrue();
        assertThat(session.error(attStatus).code()).isEqualTo("HOST_ATTESTATION_REQUIRED");

        CallToolResult uploadStatus = session.callUnsigned("artifact_status", Status.ofUpload(ID, null));
        assertThat(uploadStatus.isError()).isTrue();
        assertThat(session.error(uploadStatus).code()).isEqualTo("ARTIFACT_NOT_FOUND");

        CallToolResult chunk = session.callUnsigned("artifact_chunk", Chunk.of(ID, 0, BODY, null));
        assertThat(chunk.isError()).isTrue();
        assertThat(session.error(chunk).code()).isEqualTo("ARTIFACT_NOT_FOUND");

        assertThat(rows(dataSource)).isEqualTo(rowsBefore);
        assertThat(files(environment)).isEqualTo(filesBefore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9633")
    @ParameterizedTest(name = "{0}")
    @MethodSource("org.veridger.mcp.support.ToolNames#attachment")
    @DisplayName("ATA-018: an author with no live grant gets SESSION_NOT_GRANTED; no row, no file")
    void noLiveGrant(String tool, McpSession session, @Autowired DataSource dataSource,
            @Autowired Environment environment) {
        String author = "claude:nogrant" + UUID.randomUUID().toString().substring(0, 8);

        refused(session, dataSource, environment, tool, author, true, "SESSION_NOT_GRANTED");
    }

    private static String stored(McpSession session, String author, byte[] body) {
        AttachmentOutputs.Begun begun = session.ok("artifact_begin",
                Begin.of("gate-download-" + UUID.randomUUID(), "a.bin", "application/octet-stream", body, author),
                AttachmentOutputs.Begun.class);
        session.ok("artifact_chunk", Chunk.of(begun.files().getFirst().uploadId(), 0, body, author),
                AttachmentOutputs.Received.class);
        session.ok("artifact_finish", new Finish(begun.attachmentId(), author), AttachmentOutputs.Finished.class);
        return begun.attachmentId();
    }

    private static Map<String, Object> pageOf(String ticket, @Nullable String attestation) {
        Map<String, Object> call = new LinkedHashMap<>();
        call.put("downloadTicket", ticket);
        call.put("offsetBytes", 0);
        call.put("maxBytes", 64);
        if (attestation != null) {
            call.put("_hostAttestation", attestation);
        }
        return call;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0561")
    @Test
    @DisplayName("ATA-059: artifact_download_chunk is outside the write gate: the ticket alone authorizes it, an attestation "
            + "neither is needed nor changes the reader nor stands in for a ticket, and a read leaves no row and no file")
    void downloadChunkIsAuthorizedByTheTicketAlone(McpSession session, Scenario scenario,
            @Autowired DataSource dataSource, @Autowired Environment environment, @Autowired KeyRing keys) {
        assertThat(ToolContract.ATTACHMENT).doesNotContainAnyElementsOf(ToolContract.DOWNLOAD);
        String author = scenario.actorWith("gate-download", "issue");
        String stranger = scenario.actorWith("gate-download-other", "issue");
        byte[] body = "a body that the ticket reads".getBytes(StandardCharsets.UTF_8);
        String ticket = session.ok("artifact_read", new Read(stored(session, author, body), null, author),
                AttachmentOutputs.Download.class).downloadTicket();
        long rowsBefore = rows(dataSource);
        List<Path> filesBefore = files(environment);

        // no attestation at all, a text that is none, and the attestation of another author: the reader is the one of the ticket
        for (String attestation : Arrays.asList(null, "not-an-attestation", stranger,
                "claude:nogrant" + UUID.randomUUID().toString().substring(0, 8))) {
            var page = session.ok("artifact_download_chunk", pageOf(ticket, attestation),
                    AttachmentOutputs.DownloadChunk.class);
            assertThat(Base64.getDecoder().decode(page.data())).isEqualTo(body);
        }
        // a real attestation of the host key, bound to this very call, does not stand in for a ticket
        keys.enroll();
        Map<String, Object> forged = pageOf("forged-ticket", null);
        forged.put("_hostAttestation", keys.token(author, "artifact_download_chunk", "", ArgumentsDigest.of(forged)));
        assertThat(session.failed("artifact_download_chunk", forged).code()).isEqualTo("VALIDATION_FAILED");

        assertThat(rows(dataSource)).isEqualTo(rowsBefore);
        assertThat(files(environment)).isEqualTo(filesBefore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9634")
    @Test
    @DisplayName("ATA-060: a ticket of an author with no live grant is SESSION_NOT_GRANTED on artifact_download_chunk; no row, no file")
    void downloadChunkOfAnAuthorWithoutAGrant(McpSession session, @Autowired DataSource dataSource,
            @Autowired Environment environment, @Autowired AttachmentDownloadTickets tickets) {
        String author = "claude:nogrant" + UUID.randomUUID().toString().substring(0, 8);
        long rowsBefore = rows(dataSource);
        List<Path> filesBefore = files(environment);

        CallToolResult result = session.callUnsigned("artifact_download_chunk",
                pageOf(tickets.issue(author, ID, 0).value(), null));

        assertThat(result.isError()).isTrue();
        assertThat(session.error(result).code()).isEqualTo("SESSION_NOT_GRANTED");
        assertThat(rows(dataSource)).isEqualTo(rowsBefore);
        assertThat(files(environment)).isEqualTo(filesBefore);
    }
}
