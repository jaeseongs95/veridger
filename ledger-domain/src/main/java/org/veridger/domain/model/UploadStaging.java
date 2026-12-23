// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.rule.UploadState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.StorageKey;

/** One file of an attachment bundle upload in progress (the one mutable table of attachments). */
public record UploadStaging(
        String id,
        String attachmentId,
        @PositiveOrZero int seq,
        AuthorId owner,
        String operationKey,
        String fileName,
        String mediaType,
        @PositiveOrZero long declaredSize,
        Sha256 declaredSha256,
        @PositiveOrZero long receivedBytes,
        @PositiveOrZero long storedBytes,
        @PositiveOrZero long nextSequence,
        @Nullable Sha256 lastChunkSha256,
        StorageKey storageKey,
        String keyId,
        UploadState state,
        Instant expiresAt,
        Instant createdAt,
        Instant updatedAt,
        @Nullable String storageDirectory) {

    public UploadStaging(String id, String attachmentId, int seq, AuthorId owner, String operationKey, String fileName,
            String mediaType, long declaredSize, Sha256 declaredSha256, long receivedBytes, long storedBytes,
            long nextSequence, @Nullable Sha256 lastChunkSha256, StorageKey storageKey, String keyId, UploadState state,
            Instant expiresAt, Instant createdAt, Instant updatedAt) {
        this(id, attachmentId, seq, owner, operationKey, fileName, mediaType, declaredSize, declaredSha256, receivedBytes,
                storedBytes, nextSequence, lastChunkSha256, storageKey, keyId, state, expiresAt, createdAt, updatedAt, null);
    }
}
