// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Recorded status of the last or currently queued OS-updater run ({@code request.properties} / {@code status.properties}). */
public record UpdateStatus(State state, String targetVersion, String updatedAt, String detail) {

    public enum State {
        IDLE,
        STAGING,
        PENDING,
        SUCCEEDED,
        ROLLED_BACK,
        RECOVERY_REQUIRED,
        FAILED;

        /** Parses a persisted state token, falling back to {@link #IDLE} when blank or unknown. */
        public static State parse(@Nullable String raw) {
            if (raw != null) {
                for (State candidate : values()) {
                    if (Objects.equals(candidate.name(), raw)) {
                        return candidate;
                    }
                }
            }
            return IDLE;
        }
    }

    public static UpdateStatus idle() {
        return new UpdateStatus(State.IDLE, "", "", "");
    }
}
