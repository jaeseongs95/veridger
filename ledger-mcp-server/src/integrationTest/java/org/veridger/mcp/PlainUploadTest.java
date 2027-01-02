// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.GrantService;
import org.veridger.application.admin.GrantService.RevokeCommand;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.mcp.support.AttachmentCalls;
import org.veridger.mcp.support.AttachmentCalls.Begin;
import org.veridger.mcp.support.AttachmentCalls.BeginFile;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.HttpAnswer;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.support.StagedUpload;
import org.veridger.mcp.support.TransferHttp;
import org.veridger.mcp.support.TransferHttp.Chunk;
import org.veridger.mcp.tool.AttachmentOutputs;
import org.veridger.mcp.upload.TransferHeaders;
import org.veridger.testing.TestOwners;

/** Evidence of an agent that has no {@code ledger-cli}: texts go with one MCP call, and files with one plain request each. */
@VeridgerKind("INT")
@McpServerTest
class PlainUploadTest {

    private static byte[] file(int length) {
        return IntStream.range(0, length / 8 + 1).mapToObj("%07d "::formatted).collect(Collectors.joining()).substring(0, length)
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] stored(McpSession session, TransferHttp http, String author, String attachmentId, int seq)
            throws Exception {
        String ticket = session.ok("artifact_read", new Read(attachmentId, seq, author), AttachmentOutputs.Download.class)
                .downloadTicket();
        return http.download(ticket).body();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10365")
    @Test
    @DisplayName("artifact_begin with the text of each file answers a sealed attachment in one call, and the same call again answers it again; a file with both a text and a SHA-256, and an author without a write grant, are refused")
    void aTextIsEvidenceAfterOneCall(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("web-text", "issue");
        // a text of more than one chunk, one of characters of several bytes, and an empty one
        String large = "a line of the log\n".repeat(AttachmentProperties.CHUNK_BYTES / 16);
        Begin call = Begin.ofBundle(UUID.randomUUID().toString(), List.of(BeginFile.ofText("log.txt", large),
                BeginFile.ofText("report.md", "# 결과\n통과 ✓\n"), BeginFile.ofText("empty.txt", "")), author);

        AttachmentOutputs.Begun begun = session.ok("artifact_begin", call, AttachmentOutputs.Begun.class);

        assertThat(begun.sealed()).isTrue();
        assertThat(stored(session, http, author, begun.attachmentId(), 0)).isEqualTo(large.getBytes(StandardCharsets.UTF_8));
        assertThat(stored(session, http, author, begun.attachmentId(), 1))
                .isEqualTo("# 결과\n통과 ✓\n".getBytes(StandardCharsets.UTF_8));
        assertThat(stored(session, http, author, begun.attachmentId(), 2)).isEmpty();
        AttachmentOutputs.Begun again = session.ok("artifact_begin", call, AttachmentOutputs.Begun.class);
        assertThat(again.attachmentId()).isEqualTo(begun.attachmentId());
        assertThat(again.sealed()).isTrue();

        BeginFile both = new BeginFile("both.txt", "text/plain", 2L, "ab".repeat(32), "hi");
        session.refused("artifact_begin", Begin.ofBundle(UUID.randomUUID().toString(), List.of(both), author), "files[0].text", "exactly one");
        assertThat(session.failed("artifact_begin", Begin.ofBundle(UUID.randomUUID().toString(),
                List.of(BeginFile.ofText("a.txt", "hi")), "claude:nobody-granted-this")).code())
                .isEqualTo("SESSION_NOT_GRANTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10366")
    @Test
    @DisplayName("a file is uploaded with one plain PUT and its ticket, and the bundle is sealed with its last file; a file of several chunks goes on after a broken transfer; a ticket whose file is stored, another size, another SHA-256, a missing ticket and a revoked grant are refused")
    void aFileIsUploadedWithOneRequest(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("web-file", "issue");
        byte[] small = file(300);
        byte[] large = file(2 * AttachmentProperties.CHUNK_BYTES + 100);
        StagedUpload staged = StagedUpload.begin(session, author, small, large);
        String ofSmall = staged.files().getFirst().ticket();
        String ofLarge = staged.files().get(1).ticket();

        assertThat(http.put(null, small).statusCode()).isEqualTo(403);
        assertThat(http.put(ofSmall + "x", small).statusCode()).isEqualTo(403);
        HttpAnswer<String> shorter = http.put(ofSmall, file(299));
        assertThat(shorter.statusCode()).isEqualTo(409);
        assertThat(shorter.body()).contains("ARTIFACT_HASH_MISMATCH");
        byte[] other = small.clone();
        other[0] = '#';
        assertThat(http.put(ofSmall, other).body()).contains("ARTIFACT_HASH_MISMATCH");
        // a refused body stored nothing, so the right one is still taken
        HttpAnswer<String> taken = http.put(ofSmall, small);
        assertThat(taken.statusCode()).isEqualTo(200);
        assertThat(taken.body()).contains("\"sealed\":false", staged.attachmentId());
        HttpAnswer<String> repeated = http.put(ofSmall, small);
        assertThat(repeated.statusCode()).isEqualTo(409);
        assertThat(repeated.body()).contains("ARTIFACT_CHUNK_CONFLICT");

        // the transfer broke off after the first chunk
        assertThat(http.post(ofLarge, Chunk.ofUpload(staged.files().get(1).uploadId(), 0,
                Arrays.copyOf(large, AttachmentProperties.CHUNK_BYTES))).statusCode()).isEqualTo(200);
        assertThat(http.send(http.requestWithoutVersion(TransferHttp.UPLOAD_PATH).header(TransferHeaders.UPLOAD, ofLarge)
                .method("PUT").chunkedBody(Arrays.copyOf(large, AttachmentProperties.CHUNK_BYTES + 5)))
                .body()).contains("ARTIFACT_INCOMPLETE");
        assertThat(http.put(ofLarge, large).body()).contains("\"sealed\":true");
        assertThat(stored(session, http, author, staged.attachmentId(), 0)).isEqualTo(small);
        assertThat(stored(session, http, author, staged.attachmentId(), 1)).isEqualTo(large);

        String later = StagedUpload.begin(session, author, small).first().ticket();
        scenario.bean(GrantService.class).revoke(new RevokeCommand(author, scenario.projectId(), null), TestOwners.OWNER);
        assertThat(http.put(later, small).statusCode()).isEqualTo(403);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10462")
    @Test
    @DisplayName("a file of several chunks with another content of the same size leaves nothing stored, so the right file is taken next; a wrong part that a broken request left is discarded when the right file arrives, and the next request stores it")
    void aWrongFileDoesNotBlockTheUpload(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("web-wrong", "issue");
        byte[] large = file(2 * AttachmentProperties.CHUNK_BYTES + 100);
        byte[] other = large.clone();
        other[0] = '#';
        StagedUpload staged = StagedUpload.begin(session, author, large, large);
        String once = staged.files().getFirst().ticket();
        String broken = staged.files().get(1).ticket();

        assertThat(http.put(once, other).body()).contains("ARTIFACT_HASH_MISMATCH");
        assertThat(received(session, http, once, staged.files().getFirst().uploadId())).isZero();
        assertThat(http.put(once, large).body()).contains("\"sealed\":false");

        assertThat(http.send(http.requestWithoutVersion(TransferHttp.UPLOAD_PATH).header(TransferHeaders.UPLOAD, broken)
                .method("PUT").chunkedBody(Arrays.copyOf(other, AttachmentProperties.CHUNK_BYTES + 5)))
                .body()).contains("ARTIFACT_INCOMPLETE");
        assertThat(http.put(broken, large).body()).contains("ARTIFACT_CHUNK_CONFLICT");
        assertThat(received(session, http, broken, staged.files().get(1).uploadId())).isZero();
        assertThat(http.put(broken, large).body()).contains("\"sealed\":true");
        assertThat(stored(session, http, author, staged.attachmentId(), 0)).isEqualTo(large);
        assertThat(stored(session, http, author, staged.attachmentId(), 1)).isEqualTo(large);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10476")
    @Test
    @DisplayName("a file to be sent afterwards without a size is refused; an empty file is taken once like any other, and its "
            + "ticket again is refused; a file of an upload that expired is refused before its body is read")
    void aTicketFileIsTakenOnceWhileItsUploadIsOpen(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("web-once", "issue");
        session.refused("artifact_begin", Begin.ofBundle(UUID.randomUUID().toString(),
                List.of(new BeginFile("no-size.bin", "application/octet-stream", null, AttachmentCalls.sha256(file(3)), null)),
                author), "files[0].size", "required");

        byte[] small = file(300);
        StagedUpload staged = StagedUpload.begin(session, author, new byte[0], small);
        String empty = staged.files().getFirst().ticket();
        assertThat(http.put(empty, new byte[0]).body()).contains("\"sealed\":false");
        assertThat(http.put(empty, new byte[0]).body()).contains("ARTIFACT_CHUNK_CONFLICT");
        assertThat(http.put(staged.files().get(1).ticket(), small).body()).contains("\"sealed\":true");

        StagedUpload expired = StagedUpload.begin(session, author, new byte[0], small);
        // the connections of the ledger do not commit by themselves
        scenario.bean(TransactionTemplate.class).executeWithoutResult(_ -> assertThat(scenario.bean(JdbcClient.class)
                .sql("UPDATE upload_staging SET expires_at = created_at WHERE attachment_id = ?")
                .param(expired.attachmentId()).update()).isEqualTo(2));
        HttpAnswer<String> late = http.put(expired.files().getFirst().ticket(), new byte[0]);
        assertThat(late.statusCode()).isEqualTo(409);
        assertThat(late.body()).contains("ARTIFACT_EXPIRED");
        assertThat(http.put(expired.files().get(1).ticket(), small).body()).contains("ARTIFACT_EXPIRED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10477")
    @Test
    @DisplayName("a bundle of a text and a file is sealed by the request of its file, and the same artifact_begin again tells that it "
            + "is sealed")
    void theSameBeginTellsThatAMixedBundleIsSealed(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("web-mixed", "issue");
        byte[] small = file(300);
        Begin call = Begin.ofBundle(UUID.randomUUID().toString(), List.of(BeginFile.ofText("notes.md", "# 메모\n"),
                BeginFile.of("file.bin", "application/octet-stream", small)), author);
        AttachmentOutputs.Begun begun = session.ok("artifact_begin", call, AttachmentOutputs.Begun.class);
        assertThat(begun.sealed()).isFalse();

        assertThat(http.put(begun.files().get(1).uploadTicket(), small).body()).contains("\"sealed\":true");

        assertThat(session.ok("artifact_begin", call, AttachmentOutputs.Begun.class).sealed()).isTrue();
        assertThat(stored(session, http, author, begun.attachmentId(), 1)).isEqualTo(small);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10512")
    @Test
    @DisplayName("a bundle with an empty file is not sealed by its other file: the empty one has to be sent, and it is refused "
            + "when its declared SHA-256 is not that of nothing")
    void anEmptyFileHasToBeSent(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("web-empty", "issue");
        byte[] small = file(300);
        StagedUpload staged = StagedUpload.begin(session, author, small, new byte[0]);

        HttpAnswer<String> first = http.put(staged.files().getFirst().ticket(), small);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.body()).contains("\"sealed\":false");
        HttpAnswer<String> empty = http.put(staged.files().get(1).ticket(), new byte[0]);
        assertThat(empty.statusCode()).isEqualTo(200);
        assertThat(empty.body()).contains("\"sealed\":true");

        AttachmentOutputs.Begun wrong = session.ok("artifact_begin", Begin.ofBundle(UUID.randomUUID().toString(),
                List.of(new BeginFile("empty.bin", "application/octet-stream", 0L, AttachmentCalls.sha256(small), null)), author),
                AttachmentOutputs.Begun.class);
        HttpAnswer<String> refused = http.put(wrong.files().getFirst().uploadTicket(), new byte[0]);
        assertThat(refused.statusCode()).isEqualTo(409);
        assertThat(refused.body()).contains("ARTIFACT_HASH_MISMATCH");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10844")
    @Test
    @DisplayName("a plain upload is stored byte for byte whatever Content-Type it names, also that of a form")
    void theContentTypeDoesNotChangeAPlainUpload(McpSession session, Scenario scenario, TransferHttp http) throws Exception {
        String author = scenario.actorWith("web-type", "issue");
        // broken percent escapes, which no form can be read from, and text that reads as the fields of a form
        byte[][] files = {"%zz and 100%".getBytes(StandardCharsets.UTF_8), "a=b&c".getBytes(StandardCharsets.UTF_8)};
        for (@Nullable String type : Arrays.asList(null, "application/octet-stream", "application/x-www-form-urlencoded",
                "multipart/form-data; boundary=x", "multipart/mixed; boundary=x")) {
            StagedUpload staged = StagedUpload.begin(session, author, files);
            for (int seq = 0; seq < files.length; seq++) {
                HttpAnswer<String> taken = http.put(staged.files().get(seq).ticket(), files[seq], type);
                assertThat(taken.statusCode()).as("%s: %s", type, taken.body()).isEqualTo(200);
            }
            // the bundle is sealed, and its files can be read, once the last of them is there
            for (int seq = 0; seq < files.length; seq++) {
                assertThat(stored(session, http, author, staged.attachmentId(), seq)).as("type %s", type).isEqualTo(files[seq]);
            }
        }
    }

    private static long received(McpSession session, TransferHttp http, String ticket, String uploadId) throws Exception {
        return session.mapper().readTree(http.uploadProgress(ticket, uploadId).body()).path("received").asLong();
    }
}
