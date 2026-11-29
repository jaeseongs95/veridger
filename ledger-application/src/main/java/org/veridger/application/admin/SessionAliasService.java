// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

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

    public void grant(GrantCommand command, String name, OwnerIdentity owner) {
        String alias = TextRule.SESSION_ALIAS.required(name);
        AuthorId author = Authors.of(command.author());
        grants.grant(command, owner);
        save(author, alias, owner);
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
