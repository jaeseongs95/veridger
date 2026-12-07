// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

/**
 * The orders of the grants list. Each ends with the author, so a keyset page continues after one session exactly.
 * A session without a value of the order (never used, no expiring live grant) comes after every session with one.
 */
public enum SessionSort {

    /** The alias in any case, or the author where there is no alias, A to Z. */
    ALIAS,

    /** The latest use of a grant of the session generation, the most recent first. */
    RECENT,

    /** The earliest end of a live grant, the soonest first. */
    EXPIRY
}
