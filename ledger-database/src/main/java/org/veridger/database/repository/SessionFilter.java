// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;

/**
 * What the grants list narrows the sessions by. Every field is optional: a {@code null} text or list narrows nothing.
 * A session is listed when its author or its alias contains {@code search} (any case), its author belongs to
 * {@code host}, and it holds a live grant on one of {@code projects} with one of {@code grantScopes} (the stored scope
 * names). An empty list is a narrowing that no session passes.
 *
 * @param search      text of the session ID or of the alias
 * @param host        the host of the author (the text before the colon)
 * @param projects    the project IDs a live grant must name
 * @param grantScopes the stored names of the scopes a live grant must hold
 */
public record SessionFilter(String search, String host, List<String> projects, List<String> grantScopes) {

    /** No narrowing at all: every listed session. */
    public static final SessionFilter ALL = new SessionFilter(null, null, null, null);

    boolean matchesNothing() {
        return (projects != null && projects.isEmpty()) || (grantScopes != null && grantScopes.isEmpty());
    }

    boolean needsLiveGrant() {
        return projects != null || grantScopes != null;
    }
}
