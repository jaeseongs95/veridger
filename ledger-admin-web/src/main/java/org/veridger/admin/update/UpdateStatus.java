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
        FAILED,
        /** The recorded state cannot be read (a damaged or refused state file); no update may start until it can. */
        UNKNOWN;

        /** Parses a persisted state token; {@link #UNKNOWN} when it is missing, blank or not a state of this version. */
        public static State parse(@Nullable String raw) {
            if (raw != null) {
                for (State candidate : values()) {
                    if (Objects.equals(candidate.name(), raw)) {
                        return candidate;
                    }
                }
            }
            return UNKNOWN;
        }
    }

    public static UpdateStatus idle() {
        return new UpdateStatus(State.IDLE, "", "", "");
    }

    public static UpdateStatus unknown() {
        return new UpdateStatus(State.UNKNOWN, "", "", "");
    }
}
