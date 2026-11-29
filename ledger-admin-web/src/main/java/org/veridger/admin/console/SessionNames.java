// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.database.repository.LedgerSessionRepository.Session;
import org.veridger.domain.value.AuthorId;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** Gives each rendered page a consistent set of session display names with one database read. */
@Component
@RequestScope
public class SessionNames {

    private final SessionAliasService service;
    private Map<String, List<Session>> sessions;

    public SessionNames(SessionAliasService service) {
        this.service = service;
    }

    public String alias(String author) {
        Session session = current(author);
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
        Session session = generations(author).stream()
                .filter(row -> row.openedAt() == null || !row.openedAt().isAfter(at))
                .max(Comparator.comparingLong(Session::number)).orElse(null);
        return namedAuthor(session, author);
    }

    public String labelHistory(String author, long historyId) {
        Session session = generations(author).stream().filter(row -> historyId > row.historyAfterId())
                .max(Comparator.comparingLong(Session::number)).orElse(null);
        return namedAuthor(session, author);
    }

    private static String namedAuthor(Session session, String author) {
        return session == null || session.alias() == null ? author : session.alias();
    }

    public Session current(String author) {
        return generations(author).stream().max(Comparator.comparingLong(Session::number)).orElse(null);
    }

    public List<String> visibleAuthors() {
        return sessions().keySet().stream().filter(AuthorId::isSessionId)
                .filter(author -> !current(author).deleted()).toList();
    }

    private List<Session> generations(String author) {
        return AuthorId.isSessionId(author) ? sessions().getOrDefault(author, List.of()) : List.of();
    }

    private Map<String, List<Session>> sessions() {
        if (sessions == null) {
            sessions = service.sessions().stream().collect(Collectors.groupingBy(Session::author));
        }
        return sessions;
    }
}
