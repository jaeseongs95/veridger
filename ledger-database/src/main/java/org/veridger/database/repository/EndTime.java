// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The end of a row that has a beginning (a revoked session, a retired key). The end is never before the beginning: when the clock
 * was set back in between, the row ends at the time it began, so a revocation always holds. The rotation of a refresh token,
 * which ends its use, is written by the same rule.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class EndTime {

    /** The assignments of the {@code SET} clause that end a row: the time of {@code :at}, or its beginning when that is later. */
    static final String REVOKED_SINCE_CREATED = "revoked_at = CASE WHEN created_at > :at THEN created_at ELSE :at END";
    static final String REVOKED_SINCE_GRANTED = "revoked_at = CASE WHEN granted_at > :at THEN granted_at ELSE :at END";
    static final String REVOKED_SINCE_ISSUED = "revoked_at = CASE WHEN issued_at > :at THEN issued_at ELSE :at END";
    static final String REVOKED_SINCE_REGISTERED =
            "revoked_at = CASE WHEN registered_at > :at THEN registered_at ELSE :at END";
    static final String ROTATED_SINCE_ISSUED = "rotated_at = CASE WHEN issued_at > :at THEN issued_at ELSE :at END";
    static final String RETIRED_SINCE_CREATED = "retired_at = CASE WHEN created_at > :at THEN created_at ELSE :at END";
}
