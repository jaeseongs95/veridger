// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import org.jspecify.annotations.Nullable;

/**
 * Closed set of completion verification statuses reported for a target: {@link #PASSED} when no gap exists, or the
 * corresponding {@link VerificationGap}.
 */
public enum VerificationTargetStatus {
    PASSED,
    NONE,
    LATEST_FAILED,
    STALE_AFTER_RETURN;

    /** Maps a nullable {@link VerificationGap} to its target status ({@code null} means {@link #PASSED}). */
    public static VerificationTargetStatus fromGap(@Nullable VerificationGap gap) {
        if (gap == null) {
            return PASSED;
        }
        return switch (gap) {
            case NONE -> NONE;
            case LATEST_FAILED -> LATEST_FAILED;
            case STALE_AFTER_RETURN -> STALE_AFTER_RETURN;
        };
    }
}
