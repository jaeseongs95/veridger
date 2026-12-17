// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;

/** Which failure of an upload a client may retry. */
class ArtifactRetryTest {

    private static Map<String, List<String>> limit(String kind) {
        return Map.of(ArtifactRetry.LIMIT_KEY, List.of(kind));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ArtifactRetryTest.busyIsRetryableIncompleteIsNot()")
    @DisplayName("ATA-040: the busy append is retryable; the incomplete upload is not (the caller sends the missing chunk first)")
    void busyIsRetryableIncompleteIsNot() {
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_BUSY, Map.of())).contains(true);
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_INCOMPLETE, Map.of())).contains(false);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ArtifactRetryTest.everyUploadCodeHasAnAnswer()")
    @DisplayName("ATA-040: the storage and key failures are not retryable, and every code of the upload tools has an answer (edition 9 supplement)")
    void everyUploadCodeHasAnAnswer() {
        assertThat(List.of(InfrastructureCode.ARTIFACT_STORAGE_IO_ERROR, InfrastructureCode.ARTIFACT_STORAGE_UNSAFE,
                InfrastructureCode.ARTIFACT_KEY_MISSING))
                .allSatisfy(code -> assertThat(ArtifactRetry.retryable(code, Map.of())).contains(false));
        List<org.veridger.domain.error.ErrorCode> uploadCodes = java.util.stream.Stream
                .<org.veridger.domain.error.ErrorCode[]>of(ConflictCode.values(), InfrastructureCode.values(),
                        LookupCode.values(), ValidationCode.values())
                .flatMap(java.util.Arrays::stream)
                .filter(code -> code.name().startsWith("ARTIFACT_") || code.name().equals("CHUNK_HASH_MISMATCH"))
                .toList();
        assertThat(uploadCodes).hasSize(16)
                .allSatisfy(code -> assertThat(ArtifactRetry.retryable(code, Map.of())).isPresent());
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ArtifactRetryTest.theLimitDecidesByItsKind()")
    @DisplayName("ATA-040: ARTIFACT_LIMIT is retryable for the staging budget and the open uploads, not for the file size, manifest size, chunk count and attachment budget, and not when no limit or an unknown limit is named")
    void theLimitDecidesByItsKind() {
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_LIMIT, limit(ArtifactLimitKind.STAGING_BUDGET.wireValue())))
                .contains(true);
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_LIMIT, limit(ArtifactLimitKind.OPEN_UPLOADS.wireValue())))
                .contains(true);
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_LIMIT, limit(ArtifactLimitKind.FILE_SIZE.wireValue())))
                .contains(false);
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_LIMIT, limit(ArtifactLimitKind.MANIFEST_SIZE.wireValue())))
                .contains(false);
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_LIMIT, limit(ArtifactLimitKind.CHUNK_COUNT.wireValue())))
                .contains(false);
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_LIMIT, limit(ArtifactLimitKind.ATTACHMENT_BUDGET.wireValue())))
                .contains(false);
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_LIMIT, limit("unknown-limit"))).contains(false);
        assertThat(ArtifactRetry.retryable(ConflictCode.ARTIFACT_LIMIT, Map.of())).contains(false);
        assertThat(ArtifactLimitKind.fromWireValue(null)).isEmpty();
        assertThat(ArtifactLimitKind.fromWireValue("unknown-limit")).isEmpty();
        for (ArtifactLimitKind kind : ArtifactLimitKind.values()) {
            assertThat(ArtifactLimitKind.fromWireValue(kind.wireValue())).contains(kind);
        }
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ArtifactRetryTest.theOtherUploadCodesAreNotRetryable()")
    @DisplayName("ATA-040: the full disk, the expired, hash, conflict, not found, corrupted and purpose errors are not retryable")
    void theOtherUploadCodesAreNotRetryable() {
        assertThat(List.of(ConflictCode.ARTIFACT_STORAGE_FULL, ConflictCode.ARTIFACT_EXPIRED, ConflictCode.ARTIFACT_HASH_MISMATCH,
                ConflictCode.CHUNK_HASH_MISMATCH, ConflictCode.ARTIFACT_CHUNK_CONFLICT, ConflictCode.ARTIFACT_OPERATION_CONFLICT,
                ConflictCode.ARTIFACT_MCP_CHUNK_DISABLED))
                .allSatisfy(code -> assertThat(ArtifactRetry.retryable(code, Map.of())).contains(false));
        assertThat(ArtifactRetry.retryable(LookupCode.ARTIFACT_NOT_FOUND, Map.of())).contains(false);
        assertThat(ArtifactRetry.retryable(InfrastructureCode.ARTIFACT_CORRUPTED, Map.of())).contains(false);
        assertThat(ArtifactRetry.retryable(ValidationCode.ARTIFACT_UNSUPPORTED_PURPOSE, Map.of())).contains(false);
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ArtifactRetryTest.theStorageCodesAreThoseOfTheCommonTable()")
    @DisplayName("ATA-041: the storage codes are those of design 3.2 (IO_ERROR, UNSAFE, KEY_MISSING); the settings failure of the key directory is no code of a tool")
    void theStorageCodesAreThoseOfTheCommonTable() {
        List<String> infrastructure = java.util.Arrays.stream(InfrastructureCode.values()).map(Enum::name).toList();

        assertThat(infrastructure).contains("ARTIFACT_STORAGE_IO_ERROR", "ARTIFACT_STORAGE_UNSAFE", "ARTIFACT_KEY_MISSING",
                "ARTIFACT_CORRUPTED").doesNotContain("ARTIFACT_STORAGE_FAILED", "ARTIFACT_KEY_DIRECTORY_INSIDE_STORAGE");
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ArtifactRetryTest.aCodeOfNoUploadToolHasNoAnswer()")
    @DisplayName("ATA-040: a code of no upload tool has no answer")
    void aCodeOfNoUploadToolHasNoAnswer() {
        assertThat(ArtifactRetry.retryable(TrustCode.HOST_ATTESTATION_REQUIRED, Map.of())).isEmpty();
        assertThat(ArtifactRetry.retryable(ConflictCode.VERSION_CONFLICT, Map.of())).isEmpty();
    }
}
