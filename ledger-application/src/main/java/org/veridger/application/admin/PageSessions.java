// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.value.AuthorId;
import org.springframework.stereotype.Component;

/** The sessions of the authors a page shows, read once for the page (the cost follows the page, not the number of sessions). */
@Component
public class PageSessions {

    private final SessionAliasService aliases;

    public PageSessions(SessionAliasService aliases) {
        this.aliases = aliases;
    }

    /** The generations of the sessions among {@code authors} (an author that is no session ID, or is absent, has none). */
    public List<LedgerSession> of(Stream<@Nullable String> authors) {
        return aliases.sessionsFor(authors.filter(Objects::nonNull).filter(AuthorId::isSessionId).distinct().toList());
    }
}
