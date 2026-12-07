// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

/** What the live grants of a listed session are, as the grants list narrows by it. */
public enum SessionListStatus {

    /** Any session. */
    ANY,

    /** A session that holds at least one live grant. */
    GRANTED,

    /** A session that holds no live grant. */
    NONE,

    /** A session with a live grant that ends within 30 days. */
    EXPIRING
}
