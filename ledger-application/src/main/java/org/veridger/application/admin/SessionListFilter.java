// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the grants list narrows the sessions by. Every field is optional: a {@code null} text or list narrows nothing. A
 * session is listed when its author or its alias contains {@code search} (any case), its author belongs to {@code host}, it
 * holds a live grant on one of {@code projects} with one of {@code grantScopes} (the stored scope names), and its live grants
 * are in the {@code status} asked for. An empty list is a narrowing that no session passes.
 *
 * @param search      text of the session ID or of the alias
 * @param host        the host of the author (the text before the colon)
 * @param projects    the project IDs a live grant must name
 * @param grantScopes the stored names of the scopes a live grant must hold
 * @param status      what the live grants of the session must be ({@code null}: anything)
 */
public record SessionListFilter(@Nullable String search, @Nullable String host, @Nullable List<String> projects,
        @Nullable List<String> grantScopes, @Nullable SessionListStatus status) {

    /** No narrowing at all: every listed session. */
    public static final SessionListFilter ALL = new SessionListFilter(null, null, null, null, null);

    /** The same narrowing in {@code wanted} status. */
    public SessionListFilter withStatus(@Nullable SessionListStatus wanted) {
        return new SessionListFilter(search, host, projects, grantScopes, wanted);
    }
}
