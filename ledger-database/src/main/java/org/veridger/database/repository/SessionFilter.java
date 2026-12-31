// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.FilterValues;

/**
 * What the grants list narrows the sessions by. Every field is optional: a {@code null} text or list narrows nothing, and so do
 * no {@code hosts}, which are never null.
 * A session is listed when it passes every narrowing that is given. Its author or its alias contains {@code search} (any
 * case), and its author belongs to one of {@code hosts}. It holds a live grant on one of {@code projects} with one of
 * {@code grantScopes} (the stored scope names), and its live grants are in the {@code status} asked for. Its author is
 * {@code author}. An empty list of projects or scopes is a narrowing that no session passes.
 *
 * @param search      text of the session ID or of the alias
 * @param hosts       the hosts of the author (the text before the colon), any of them
 * @param projects    the project IDs a live grant must name
 * @param grantScopes the stored names of the scopes a live grant must hold
 * @param status      what the live grants of the session must be ({@code null}: anything)
 * @param author      the exact author of the one session asked for ({@code null}: any)
 */
public record SessionFilter(@Nullable String search, List<String> hosts, @Nullable List<String> projects,
        @Nullable List<String> grantScopes, @Nullable SessionStatus status, @Nullable String author) {

    public SessionFilter {
        hosts = FilterValues.given(hosts);
    }

    /** No narrowing at all: every listed session. */
    public static final SessionFilter ALL = SessionFilter.of(null, List.of(), null, null);

    /** The narrowing by text, host, project and scope, in any status. */
    public static SessionFilter of(@Nullable String search, List<String> hosts, @Nullable List<String> projects,
            @Nullable List<String> grantScopes) {
        return new SessionFilter(search, hosts, projects, grantScopes, null, null);
    }

    /** The same narrowing in {@code wanted} status. */
    public SessionFilter withStatus(@Nullable SessionStatus wanted) {
        return new SessionFilter(search, hosts, projects, grantScopes, wanted, author);
    }

    /** The same narrowing for the one session of {@code exact}. */
    public SessionFilter forAuthor(@Nullable String exact) {
        return new SessionFilter(search, hosts, projects, grantScopes, status, exact);
    }

    /** The same narrowing restricted to a bounded chunk of {@code projects}. */
    SessionFilter withProjects(List<String> projectChunk) {
        return new SessionFilter(search, hosts, projectChunk, grantScopes, status, author);
    }

    /** The same narrowing restricted to a bounded chunk of {@code grantScopes}. */
    SessionFilter withGrantScopes(List<String> scopeChunk) {
        return new SessionFilter(search, hosts, projects, scopeChunk, status, author);
    }

    boolean matchesNothing() {
        return (projects != null && projects.isEmpty()) || (grantScopes != null && grantScopes.isEmpty());
    }

    boolean needsLiveGrant() {
        return projects != null || grantScopes != null;
    }
}
