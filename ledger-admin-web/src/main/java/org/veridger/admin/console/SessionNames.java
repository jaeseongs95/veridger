// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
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
    private @Nullable Map<String, List<LedgerSession>> sessions;

    public SessionNames(SessionAliasService service) {
        this.service = service;
    }

    /**
     * Takes the generations of the session authors that the page displays, which the screen of the page read with it. A page that
     * read none ({@code null}) labels the authors from every session when a template asks for a label.
     */
    public void use(@Nullable List<LedgerSession> pageSessions) {
        if (pageSessions != null) {
            sessions = pageSessions.stream().collect(Collectors.groupingBy(LedgerSession::author));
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
                .filter(row -> row.openedAt() == null || !row.openedAt().isAfter(at))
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

    public List<String> visibleAuthors() {
        return sessions().keySet().stream().filter(AuthorId::isSessionId)
                .filter(author -> !generations(author).getLast().deleted()).toList();
    }

    private List<LedgerSession> generations(String author) {
        return AuthorId.isSessionId(author) ? sessions().getOrDefault(author, List.of()) : List.of();
    }

    private Map<String, List<LedgerSession>> sessions() {
        Map<String, List<LedgerSession>> known = sessions;
        if (known == null) {
            known = service.sessions().stream().collect(Collectors.groupingBy(LedgerSession::author));
            sessions = known;
        }
        return known;
    }
}
