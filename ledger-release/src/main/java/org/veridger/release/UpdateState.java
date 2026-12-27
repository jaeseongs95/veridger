// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * How the last update of a host stands. The host updater writes the name of a state into {@code status.properties} and the admin web
 * reads it there. The two can be of different versions, so a name stays as it is once a release has written it.
 */
public enum UpdateState {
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
    public static UpdateState parse(@Nullable String raw) {
        for (UpdateState candidate : values()) {
            if (Objects.equals(candidate.name(), raw)) {
                return candidate;
            }
        }
        return UNKNOWN;
    }
}
