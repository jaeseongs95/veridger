// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The end of a row that has a beginning (a revoked session, a retired key). The end is never before the beginning: when the clock
 * was set back in between, the row ends at the time it began, so a revocation always holds.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class EndTime {

    /** The assignment of the {@code SET} clause that ends a row: the time of {@code parameter}, or {@code start} when that is later. */
    static String set(String end, String start, String parameter) {
        return "%1$s = CASE WHEN %2$s > :%3$s THEN %2$s ELSE :%3$s END".formatted(end, start, parameter);
    }
}
