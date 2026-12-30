// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.database.repository.SessionFilter;
import org.veridger.database.repository.SessionSort;
import org.veridger.database.repository.SessionStatus;
import org.veridger.domain.value.FilterValues;

/** Turns the grants list types of the application into the types of the session repository, and its rows back. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class SessionListing {

    /** The narrowing of the repository for {@code filter}, for any author. */
    static SessionFilter filter(SessionListFilter filter) {
        return new SessionFilter(filter.search(), FilterValues.given(filter.hosts()), filter.projects(), filter.grantScopes(),
                filter.status() == null ? null : SessionStatus.valueOf(filter.status().name()), null);
    }

    static SessionSort sort(SessionListSort sort) {
        return SessionSort.valueOf(sort.name());
    }

    /** The place of the repository for {@code key}; {@code null} (the first page) stays {@code null}. */
    static LedgerSessionRepository.@Nullable SessionKey key(@Nullable SessionListKey key) {
        return key == null ? null : new LedgerSessionRepository.SessionKey(key.text(), key.time(), key.author());
    }

    static SessionListKey key(LedgerSessionRepository.SessionKey key) {
        return new SessionListKey(key.text(), key.time(), key.author());
    }

    static ListedSession row(LedgerSessionRepository.ListedSession row) {
        return new ListedSession(row.session(), row.lastUsedAt(), row.earliestExpiry(), row.aliasKey());
    }
}
