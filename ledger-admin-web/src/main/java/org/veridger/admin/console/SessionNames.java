// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.value.AuthorId;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** Keeps session display names consistent within a rendered page. */
@Component
@RequestScope
public class SessionNames {

    private final SessionAliasService service;
    private Map<String, List<LedgerSession>> sessions;

    public SessionNames(SessionAliasService service) {
        this.service = service;
    }

    /** Loads the generations of the session authors displayed by this page. */
    public void loadFor(Stream<String> pageAuthors) {
        List<String> authors = pageAuthors.filter(AuthorId::isSessionId).distinct().toList();
        sessions = service.sessionsFor(authors).stream().collect(Collectors.groupingBy(LedgerSession::author));
    }

    public String alias(String author) {
        LedgerSession session = current(author);
        return session == null ? null : session.alias();
    }

    public String label(String author) {
        String alias = alias(author);
        return alias == null ? author : alias;
    }

    public String label(String author, Instant at) {
        if (at == null) {
            return label(author);
        }
        return generations(author).stream()
                .filter(row -> row.openedAt() == null || !row.openedAt().isAfter(at))
                .max(Comparator.comparingLong(LedgerSession::number)).map(LedgerSession::alias).orElse(author);
    }

    public String labelHistory(String author, long historyId) {
        return generations(author).stream().filter(row -> historyId > row.historyAfterId())
                .max(Comparator.comparingLong(LedgerSession::number)).map(LedgerSession::alias).orElse(author);
    }

    public LedgerSession current(String author) {
        List<LedgerSession> found = generations(author);
        return found.isEmpty() ? null : found.getLast();
    }

    public List<String> visibleAuthors() {
        return sessions().keySet().stream().filter(AuthorId::isSessionId)
                .filter(author -> !current(author).deleted()).toList();
    }

    private List<LedgerSession> generations(String author) {
        return AuthorId.isSessionId(author) ? sessions().getOrDefault(author, List.of()) : List.of();
    }

    private Map<String, List<LedgerSession>> sessions() {
        if (sessions == null) {
            sessions = service.sessions().stream().collect(Collectors.groupingBy(LedgerSession::author));
        }
        return sessions;
    }
}
