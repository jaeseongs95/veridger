// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Comparator;
import java.util.List;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.TextRule;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Owner-managed session aliases for display, independent of grants and ledger records. */
@Service
@Transactional
public class SessionAliasService {

    private final LedgerSessionRepository sessions;
    private final GrantService grants;
    private final OwnerAuditWriter audit;

    public SessionAliasService(LedgerSessionRepository sessions, GrantService grants, OwnerAuditWriter audit) {
        this.sessions = sessions;
        this.grants = grants;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<LedgerSession> sessions() {
        return sessions.all();
    }

    @Transactional(readOnly = true)
    public List<LedgerSession> sessionsFor(List<String> authors) {
        return sessions.findByAuthors(authors);
    }

    /**
     * Issues the grants and names the session. A grant to a listed session that has a name already may leave {@code name}
     * blank and keeps that name; a session that is new, deleted or without a name needs one.
     */
    public void grant(GrantCommand command, String name, OwnerIdentity owner) {
        if ((name == null || name.isBlank()) && named(command.author())) {
            grants.grant(command, owner);
            return;
        }
        String alias = TextRule.SESSION_ALIAS.required(name);
        AuthorId author = Authors.of(command.author());
        grants.grant(command, owner);
        save(author, alias, owner);
    }

    /** Whether the latest generation of the session is listed (not deleted) and has a name. */
    private boolean named(String author) {
        return sessions.findByAuthors(List.of(author)).stream().max(Comparator.comparingLong(LedgerSession::number))
                .filter(latest -> !latest.deleted() && latest.alias() != null).isPresent();
    }

    public void rename(String author, String name, OwnerIdentity owner) {
        save(Authors.of(author), TextRule.SESSION_ALIAS.required(name), owner);
    }

    private void save(AuthorId author, String alias, OwnerIdentity owner) {
        LedgerSession latest = sessions.lockLatest(author);
        if (latest == null) {
            sessions.insert(author, 1, alias, false, null);
        } else if (latest.deleted()) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("session", author.value()));
        } else {
            sessions.rename(latest, alias);
        }
        audit.record(owner, OwnerAction.SESSION_ALIAS_SET, author.value(), alias);
    }
}
