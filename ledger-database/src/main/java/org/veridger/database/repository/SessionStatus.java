// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Duration;

/** What the live grants of a listed session are, as the grants list narrows by it. */
public enum SessionStatus {

    /** Any session. */
    ANY,

    /** A session that holds at least one live grant. */
    GRANTED,

    /** A session that holds no live grant. */
    NONE,

    /** A session with a live grant that ends within {@link #EXPIRING_WINDOW}. */
    EXPIRING;

    /** How soon a live grant must end for its session to be expiring. */
    public static final Duration EXPIRING_WINDOW = Duration.ofDays(30);
}
