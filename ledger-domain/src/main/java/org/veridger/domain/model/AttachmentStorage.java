// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import jakarta.validation.constraints.PositiveOrZero;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.StorageKey;

/**
 * One stored encrypted copy of a file of a bundle, keyed by {@code (attachmentId, seq, rev)}: rev 0 is written when the upload
 * closes and each re-encryption adds rev {@code +1}; the current copy of a file is the row of the highest {@code rev}.
 */
public record AttachmentStorage(
        String attachmentId,
        @PositiveOrZero int seq,
        @PositiveOrZero int rev,
        StorageKey storageKey,
        String keyId,
        Instant createdAt,
        @Nullable String storageDirectory) {

    public AttachmentStorage(String attachmentId, int seq, int rev, StorageKey storageKey, String keyId,
            Instant createdAt) {
        this(attachmentId, seq, rev, storageKey, keyId, createdAt, null);
    }
}
