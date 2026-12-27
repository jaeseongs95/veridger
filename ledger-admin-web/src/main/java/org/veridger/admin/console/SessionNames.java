// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.value.AuthorId;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/**
 * Keeps session display names consistent within a rendered page. The generations come from the page when it read them
 * ({@link #use(List)}); a page that read none has the generations of an author read when a template first asks for that author,
 * once per author and request, so the cost follows the authors the page shows, never the number of sessions. That read is meant
 * and is no failure: a page of one record, such as the details of an attachment, names one author and reads none with its page.
 * The screen of a list reads the generations of its rows with them.
 */
@Component
@RequestScope
@RequiredArgsConstructor
public class SessionNames {

    private final SessionAliasService service;
    private @Nullable Map<String, List<LedgerSession>> pageSessions;
    private final Map<String, List<LedgerSession>> readOnDemand = new HashMap<>();

    /**
     * Takes the generations of the session authors that the page displays, which the screen of the page read with it. A page that
     * read none ({@code null}) leaves the generations to be read per author when a template asks for a label.
     */
    public void use(@Nullable List<LedgerSession> sessions) {
        if (sessions != null) {
            pageSessions = sessions.stream().collect(Collectors.groupingBy(LedgerSession::author));
        }
    }

    public @Nullable String alias(String author) {
        LedgerSession session = current(author);
        return session == null ? null : session.alias();
    }

    public String label(String author) {
        String alias = alias(author);
        return alias == null ? author : alias;
    }

    public String label(String author, @Nullable Instant at) {
        if (at == null) {
            return label(author);
        }
        return generations(author).stream()
                .filter(row -> {
                    Instant opened = row.openedAt();
                    return opened == null || !opened.isAfter(at);
                })
                .max(Comparator.comparingLong(LedgerSession::number)).map(LedgerSession::alias).orElse(author);
    }

    public String labelHistory(String author, long historyId) {
        return generations(author).stream().filter(row -> historyId > row.historyAfterId())
                .max(Comparator.comparingLong(LedgerSession::number)).map(LedgerSession::alias).orElse(author);
    }

    public @Nullable LedgerSession current(String author) {
        List<LedgerSession> found = generations(author);
        return found.isEmpty() ? null : found.getLast();
    }

    private List<LedgerSession> generations(String author) {
        if (!AuthorId.isSessionId(author)) {
            return List.of();
        }
        Map<String, List<LedgerSession>> page = pageSessions;
        if (page != null) {
            return page.getOrDefault(author, List.of());
        }
        return readOnDemand.computeIfAbsent(author, one -> service.sessionsFor(List.of(one)));
    }
}
