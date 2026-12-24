// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

import java.util.Objects;
import java.util.Optional;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Closed set of upload limit kinds reported in {@link ConflictCode#ARTIFACT_LIMIT} error details. */
@RequiredArgsConstructor
@Getter
public enum ArtifactLimitKind {
    FILE_SIZE("file-size", false),
    MANIFEST_SIZE("manifest-size", false),
    CHUNK_COUNT("chunk-count", false),
    ATTACHMENT_BUDGET("attachment-budget", false),
    STAGING_BUDGET("staging-budget", true),
    OPEN_UPLOADS("open-uploads", true);

    /** Wire value stored under {@link ArtifactRetry#LIMIT_KEY}. */
    private final String wireValue;
    /** Whether retrying the same request later can succeed once transient staging pressure clears. */
    private final boolean retryable;

    /** Resolves a limit wire value without string switch bytecode. */
    public static Optional<ArtifactLimitKind> fromWireValue(@Nullable String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (ArtifactLimitKind kind : values()) {
            if (Objects.equals(kind.wireValue, value)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}
