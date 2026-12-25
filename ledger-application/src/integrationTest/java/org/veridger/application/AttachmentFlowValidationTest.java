// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.attachment.AttachmentFlow;
import org.veridger.application.attachment.AttachmentProperties;
import org.veridger.application.attachment.UploadCommands.Begin;
import org.veridger.application.attachment.UploadCommands.BeginFile;
import org.veridger.application.attachment.UploadCommands.Begun;
import org.veridger.application.attachment.UploadCommands.Chunk;
import org.veridger.application.attachment.UploadService;
import org.veridger.application.support.AttachmentContext;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.UploadStagingRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Sha256;

/**
 * Boundary and failure-path validation tests for {@link AttachmentFlow} and {@link UploadService}.
 */
@VeridgerKind("INT")
@AttachmentContext
class AttachmentFlowValidationTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8022")
    @Test
    void changingTheManifestLimitAppliesToNewUploadsAndPreservesReplays(Scenario s) {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        UploadStagingRepository staging = s.bean(UploadStagingRepository.class);
        String emptyFileSha = Sha256.ofBytes(new byte[0]).hex();
        List<BeginFile> files = IntStream.range(0, 30)
                .mapToObj(i -> new BeginFile("f".repeat(500) + i + ".txt", "text/plain", 0L, emptyFileSha)).toList();
        Begin first = new Begin(Scenario.uuid(), files, "evidence");
        Begun begun = flow.begin(Scenario.AUTHOR, first);
        int originalLimit = staging.manifestLimitKiB();
        try {
            staging.setManifestLimitKiB(16);
            Expect.fails(() -> flow.begin(Scenario.AUTHOR, new Begin(Scenario.uuid(), files, "evidence")),
                    ConflictCode.ARTIFACT_LIMIT);
            assertThat(flow.begin(Scenario.AUTHOR, first).attachmentId()).isEqualTo(begun.attachmentId());
            assertThat(flow.finish(Scenario.AUTHOR, begun.attachmentId()).files()).hasSize(30);
        } finally {
            staging.setManifestLimitKiB(originalLimit);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8023")
    @Test
    @DisplayName("ATA-VAL-01 AttachmentFlow and UploadService reject invalid begin, chunk, status, and read inputs")
    void validatesBeginChunkStatusAndReadBoundaries(Scenario s) {
        AttachmentFlow flow = s.bean(AttachmentFlow.class);
        String zeroSha = Sha256.ofBytes(new byte[0]).hex();
        BeginFile validFile = new BeginFile("a.txt", "text/plain", 0L, zeroSha);

        // Begin validation: null, blank/long operationKey, empty/oversized file list, unsupported purpose
        Expect.refused(() -> flow.begin(Scenario.AUTHOR, null), "request", ValidationReason.REQUIRED);
        Expect.refused(() -> flow.begin(Scenario.AUTHOR, new Begin("", List.of(validFile), "evidence")), "operationKey",
                ValidationReason.REQUIRED);
        Expect.refused(() -> flow.begin(Scenario.AUTHOR, new Begin("x".repeat(129), List.of(validFile), "evidence")),
                "operationKey", ValidationReason.MUST_BE_AT_MOST_CHARS, "128");
        Expect.refused(() -> flow.begin(Scenario.AUTHOR, new Begin(Scenario.uuid(), List.of(), "evidence")), "files",
                ValidationReason.REQUIRED);
        List<BeginFile> tooMany = IntStream.range(0, 512)
                .mapToObj(i -> new BeginFile("f".repeat(500) + i + ".txt", "text/plain", 0L, zeroSha)).toList();
        Expect.fails(() -> flow.begin(Scenario.AUTHOR, new Begin(Scenario.uuid(), tooMany, "evidence")),
                ConflictCode.ARTIFACT_LIMIT);
        Expect.fails(() -> flow.begin(Scenario.AUTHOR, new Begin(Scenario.uuid(), List.of(validFile), "unsupported")),
                ValidationCode.ARTIFACT_UNSUPPORTED_PURPOSE);

        // Status XOR validation
        Expect.refused(() -> flow.status(Scenario.AUTHOR, null, null), "uploadId", ValidationReason.MUST_BE_EXACTLY_ONE_OF,
                "uploadId", "attachmentId");
        Expect.refused(() -> flow.status(Scenario.AUTHOR, "u1", "a1"), "uploadId", ValidationReason.MUST_BE_EXACTLY_ONE_OF,
                "uploadId", "attachmentId");

        // Read boundary validation
        Expect.refused(() -> flow.read(Scenario.AUTHOR, "att-1", 0, -1L, 10), "offsetBytes",
                ValidationReason.MUST_NOT_BE_NEGATIVE);
        Expect.refused(() -> flow.read(Scenario.AUTHOR, "att-1", 0, 0L, 0), "maxBytes", ValidationReason.OUT_OF_RANGE, "1",
                String.valueOf(AttachmentProperties.CHUNK_BYTES));
        Expect.refused(() -> flow.read(Scenario.AUTHOR, "att-1", 0, 0L, AttachmentProperties.CHUNK_BYTES + 1), "maxBytes",
                ValidationReason.OUT_OF_RANGE, "1", String.valueOf(AttachmentProperties.CHUNK_BYTES));

        // Chunk validation: null, null data, invalid base64, empty bytes, bad sha, mismatched sha
        Expect.refused(() -> flow.chunk(Scenario.AUTHOR, null), "chunk", ValidationReason.REQUIRED);
        Expect.refused(() -> flow.chunk(Scenario.AUTHOR, new Chunk("u1", 0L, null, zeroSha)), "data",
                ValidationReason.MUST_BE_AT_MOST_CHARS, "349528");
        Expect.refused(() -> flow.chunk(Scenario.AUTHOR, new Chunk("u1", 0L, "!!!not-base64!!!", zeroSha)), "data",
                ValidationReason.MUST_MATCH, "base64");
        Expect.refused(() -> flow.chunk(Scenario.AUTHOR, new Chunk("u1", 0L, "", zeroSha)), "data",
                ValidationReason.OUT_OF_RANGE, "1", String.valueOf(AttachmentProperties.CHUNK_BYTES));
        String helloB64 = Base64.getEncoder().encodeToString("hello".getBytes(StandardCharsets.UTF_8));
        Expect.refused(() -> flow.chunk(Scenario.AUTHOR, new Chunk("u1", 0L, helloB64, "bad-sha")), "chunkSha256",
                ValidationReason.MUST_BE_LOWER_CASE_HEX, "64");
        Expect.fails(() -> flow.chunk(Scenario.AUTHOR, new Chunk("u1", 0L, helloB64, zeroSha)),
                ConflictCode.CHUNK_HASH_MISMATCH);

        // Status dispatch & idempotent replay vs operation conflicts
        String opKey = Scenario.uuid();
        Begun begun = flow.begin(Scenario.AUTHOR, new Begin(opKey, List.of(validFile), "evidence"));
        assertThat(flow.status(Scenario.AUTHOR, begun.files().getFirst().uploadId(), null)).isNotNull();
        assertThat(flow.begin(Scenario.AUTHOR, new Begin(opKey, List.of(validFile), "evidence")).attachmentId())
                .isEqualTo(begun.attachmentId());
        Expect.fails(() -> flow.begin(Scenario.AUTHOR, new Begin(opKey, List.of(validFile, validFile), "evidence")),
                ConflictCode.ARTIFACT_OPERATION_CONFLICT);
        Expect.fails(() -> flow.begin(Scenario.AUTHOR, new Begin(opKey,
                List.of(new BeginFile("other.txt", "text/plain", 0L, zeroSha)), "evidence")),
                ConflictCode.ARTIFACT_OPERATION_CONFLICT);
        Expect.fails(() -> flow.begin(Scenario.AUTHOR, new Begin(opKey,
                List.of(new BeginFile("a.txt", "application/json", 0L, zeroSha)), "evidence")),
                ConflictCode.ARTIFACT_OPERATION_CONFLICT);
        Expect.fails(() -> flow.begin(Scenario.AUTHOR, new Begin(opKey,
                List.of(new BeginFile("a.txt", "text/plain", 5L, zeroSha)), "evidence")),
                ConflictCode.ARTIFACT_OPERATION_CONFLICT);

        // validateFile: null item, blank name, backslash/control char, bad mediaType, negative size, bad sha256
        Expect.refused(() -> flow.begin(Scenario.AUTHOR, new Begin(Scenario.uuid(),
                Collections.singletonList(null), "evidence")), "files[0]", ValidationReason.REQUIRED);
        Expect.refused(() -> flow.begin(Scenario.AUTHOR, new Begin(Scenario.uuid(),
                List.of(new BeginFile("", "not-a-mime", -1L, "not-sha")), "evidence")), "files[0].fileName",
                ValidationReason.REQUIRED);
        Expect.refused(() -> flow.begin(Scenario.AUTHOR, new Begin(Scenario.uuid(),
                List.of(new BeginFile("bad\\name", "text/plain", 0L, zeroSha)), "evidence")), "files[0].fileName",
                ValidationReason.MUST_BE_AT_MOST_CHARS, "512");
        Expect.refused(() -> flow.begin(Scenario.AUTHOR, new Begin(Scenario.uuid(),
                List.of(new BeginFile("bad\u0007name", "text/plain", 0L, zeroSha)), "evidence")), "files[0].fileName",
                ValidationReason.MUST_BE_AT_MOST_CHARS, "512");

        // UploadService planChunk, planFinish, resolveDuplicateBegin, attachmentStatus, fileView boundaries
        UploadService svc = s.bean(UploadService.class);
        String uid = begun.files().getFirst().uploadId();
        Sha256 helloSha = Sha256.ofBytes("hello".getBytes(StandardCharsets.UTF_8));
        Expect.refused(() -> svc.planChunk(Scenario.AUTHOR, uid, -1L, 5, helloSha), "sequence",
                ValidationReason.MUST_NOT_BE_NEGATIVE);
        Expect.refused(() -> svc.planChunk(Scenario.AUTHOR, uid, 0L, 0, helloSha), "data", ValidationReason.OUT_OF_RANGE,
                "1", String.valueOf(AttachmentProperties.CHUNK_BYTES));
        Expect.fails(() -> svc.planChunk(Scenario.AUTHOR, "not-a-uuid", 0L, 5, helloSha),
                LookupCode.ARTIFACT_NOT_FOUND);
        Expect.fails(() -> svc.planChunk(Scenario.AUTHOR, uid, 1L, 5, helloSha), ConflictCode.ARTIFACT_CHUNK_CONFLICT);
        Expect.fails(() -> svc.planChunk(Scenario.AUTHOR, uid, 0L, 5, helloSha), ConflictCode.ARTIFACT_HASH_MISMATCH);
        Expect.fails(() -> svc.planFinish(Scenario.AUTHOR, "not-a-uuid"), LookupCode.ARTIFACT_NOT_FOUND);
        Expect.fails(() -> svc.attachmentStatus(Scenario.AUTHOR, "not-a-uuid"), LookupCode.ARTIFACT_NOT_FOUND);
        Expect.fails(() -> svc.fileView(Scenario.AUTHOR, "not-a-uuid", 0), LookupCode.ARTIFACT_NOT_FOUND);
        Expect.fails(() -> svc.fileView(Scenario.AUTHOR, begun.attachmentId(), -1), LookupCode.ARTIFACT_NOT_FOUND);
        Expect.fails(() -> svc.resolveDuplicateBegin(Scenario.AUTHOR, null),
                ConflictCode.ARTIFACT_OPERATION_CONFLICT);
        Expect.fails(() -> svc.resolveDuplicateBegin(Scenario.AUTHOR,
                new Begin(Scenario.uuid(), List.of(validFile), "evidence")),
                ConflictCode.ARTIFACT_OPERATION_CONFLICT);
        assertThat(svc.resolveDuplicateBegin(Scenario.AUTHOR, new Begin(opKey, List.of(validFile), "evidence"))
                .attachmentId()).isEqualTo(begun.attachmentId());
    }
}
