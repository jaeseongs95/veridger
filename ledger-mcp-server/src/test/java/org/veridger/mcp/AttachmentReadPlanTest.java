// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.error.ToolError;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.AttachmentCalls.Read;
import org.veridger.mcp.support.Ledger;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpSession;
import org.veridger.mcp.support.Scenario;
import org.veridger.mcp.tool.AttachmentOutputs;

/**
 * R2-BLOCKING-2: for a sealed attachment {@code artifact_read} answers a plan for the local client (the file, its size and
 * digest and a download ticket) and never the content; the fields of the old paging are refused; and the guard on the size of
 * a page stays where the pages are read, {@code artifact_download_chunk} ({@code AttachmentDownloadChunkTest} ATA-055 holds the
 * bounds one by one).
 */
@McpServerTest
class AttachmentReadPlanTest {

    private static final String EVIDENCE = "Integration test evidence";
    private static final int PAGE_LIMIT = 262_144;

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("R2-BLOCKING-2: artifact_read of a sealed attachment emits a plan for the local client (attachment, file name, media type, size, sha256, download ticket, expiry) and no content, no path and no storage key")
    void r2Blocking2_theReadIsAPlanWithoutContent(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("r2-plan", "issue");
        String attachmentId = Ledger.uploadEvidence(session, author);

        CallToolResult result = session.call("artifact_read", Read.of(attachmentId, author));

        assertThat(result.isError()).as("%s", result.content()).isFalse();
        AttachmentOutputs.Download plan = session.read(result, AttachmentOutputs.Download.class);
        assertThat(plan.attachmentId()).isEqualTo(attachmentId);
        assertThat(plan.seq()).isZero();
        assertThat(plan.fileName()).isEqualTo("evidence.txt");
        assertThat(plan.mediaType()).isEqualTo("text/plain");
        assertThat(plan.size()).isEqualTo(EVIDENCE.length());
        assertThat(plan.sha256()).isEqualTo(sha256(EVIDENCE));
        assertThat(plan.downloadTicket()).isNotBlank();
        assertThat(plan.expiresAt()).isAfter(Instant.now().minusSeconds(60));

        String structured = session.mapper().writeValueAsString(result.structuredContent());
        String shown = structured + result.content();
        assertThat(shown).doesNotContain(EVIDENCE).doesNotContain(Base64.getEncoder().encodeToString(
                EVIDENCE.getBytes(StandardCharsets.UTF_8)));
        for (String key : List.of("\"text\"", "\"content\"", "\"data\":\"", "\"bytes\"", "\"path\"", "\"storageKey\"",
                "\"storage_key\"")) {
            assertThat(structured).as("the plan has no %s", key).doesNotContain(key);
        }
    }

    @Test
    @DisplayName("R2-BLOCKING-2: the fields of the old paging and of an inline read (maxBytes, offsetBytes, fields) are refused by artifact_read at that field, and nothing of the file is in the refusal")
    void r2Blocking2_theOldPagingFieldsAreRefused(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("r2-legacy", "issue");
        String attachmentId = Ledger.uploadEvidence(session, author);
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("maxBytes", 64);
        legacy.put("offsetBytes", 0);
        legacy.put("fields", List.of("text"));

        for (Map.Entry<String, Object> field : legacy.entrySet()) {
            ToolError error = session.failed("artifact_read",
                    Args.from(session.mapper(), Read.of(attachmentId, author)).with(field.getKey(), field.getValue()));

            assertThat(error.code()).as(field.getKey()).isEqualTo("VALIDATION_FAILED");
            assertThat(error.issues()).extracting(ToolError.Issue::path).containsExactly(field.getKey());
            assertThat(error.message() + error.details()).doesNotContain(EVIDENCE);
        }
    }

    @Test
    @DisplayName("R2-BLOCKING-2: the size guard stays on the page reads: with the ticket of the plan, artifact_download_chunk gives a page of at most 262144 bytes and refuses 262145 at maxBytes")
    void r2Blocking2_theGuardIsOnThePageRead(McpSession session, Scenario scenario) {
        String author = scenario.actorWith("r2-guard", "issue");
        String attachmentId = Ledger.uploadEvidence(session, author);
        String ticket = session.ok("artifact_read", Read.of(attachmentId, author), AttachmentOutputs.Download.class)
                .downloadTicket();

        Map<String, Object> within = new LinkedHashMap<>();
        within.put("downloadTicket", ticket);
        within.put("offsetBytes", 0);
        within.put("maxBytes", PAGE_LIMIT);
        AttachmentOutputs.DownloadChunk page = session.ok("artifact_download_chunk", within,
                AttachmentOutputs.DownloadChunk.class);
        assertThat(new String(Base64.getDecoder().decode(page.data()), StandardCharsets.UTF_8)).isEqualTo(EVIDENCE);

        Map<String, Object> beyond = new LinkedHashMap<>(within);
        beyond.put("maxBytes", PAGE_LIMIT + 1);
        ToolError refused = session.failed("artifact_download_chunk", beyond);
        assertThat(refused.code()).isEqualTo("VALIDATION_FAILED");
        assertThat(refused.issues()).extracting(ToolError.Issue::path).containsExactly("maxBytes");
    }
}
