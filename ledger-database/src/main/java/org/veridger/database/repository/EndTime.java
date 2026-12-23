// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

/**
 * The time that a revocation writes. A key, a client or a grant never ends before it began: when the clock was set back in
 * between, the end is the time of the beginning, so the revocation is written and does not fail.
 */
final class EndTime {

    private EndTime() {
    }

    /** The later one of the column {@code began} and the parameter {@code now}, as an SQL expression; no time when {@code now} is null. */
    static String of(String began, String now) {
        return "CASE WHEN " + began + " > " + now + " THEN " + began + " ELSE " + now + " END";
    }
}
