// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Comparator;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.database.repository.LedgerSessionRepository;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.VisibleText;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Owner-managed session aliases for display, independent of grants and ledger records. */
@Service
@Transactional
@RequiredArgsConstructor
public class SessionAliasService {

    private final LedgerSessionRepository sessions;
    private final GrantService grants;
    private final OwnerAuditWriter audit;

    @Transactional(readOnly = true)
    public List<LedgerSession> sessionsFor(List<String> authors) {
        return sessions.findByAuthors(authors);
    }

    /**
     * Issues the first grants of the session on a project ({@link GrantService#grantFirst}) and names the session. A grant to a
     * listed session that has a name already may leave {@code name} blank and keeps that name; a session that is new, deleted or
     * without a name needs one. {@code shown} is the {@link Shown} of the name that the form showed (none for a session that is
     * not listed): a name that another request gave since then is not replaced.
     */
    public void grant(GrantCommand command, @Nullable String name, @Nullable String shown, OwnerIdentity owner) {
        AuthorId author = Authors.of(command.author());
        if (VisibleText.token(name).isEmpty() && named(author.value())) {
            grants.grantFirst(command, owner);
            return;
        }
        String alias = TextRule.SESSION_ALIAS.required(name);
        LedgerSession before = grants.grantFirst(command, owner);
        requireShown(shown, before == null || before.deleted() ? null : before.alias(), author);
        save(author, sessions.lockLatest(author), alias, owner);
    }

    /** Whether the latest generation of the session is listed (not deleted) and has a name. */
    private boolean named(String author) {
        return sessions.findByAuthors(List.of(author)).stream().max(Comparator.comparingLong(LedgerSession::number))
                .filter(latest -> !latest.deleted() && latest.alias() != null).isPresent();
    }

    /** Gives the session another name, when it still has the one that the page showed ({@code shown} is its {@link Shown}). */
    public void rename(@Nullable String author, @Nullable String name, @Nullable String shown, OwnerIdentity owner) {
        AuthorId key = Authors.of(author);
        String alias = TextRule.SESSION_ALIAS.required(name);
        LedgerSession latest = sessions.lockLatest(key);
        if (latest != null && latest.deleted()) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("session", key.value()));
        }
        requireShown(shown, latest == null ? null : latest.alias(), key);
        save(key, latest, alias, owner);
    }

    private static void requireShown(@Nullable String shown, @Nullable String alias, AuthorId author) {
        Shown.require(shown, Shown.of(alias), "session", author.value());
    }

    private void save(AuthorId author, @Nullable LedgerSession latest, String alias, OwnerIdentity owner) {
        if (latest == null) {
            sessions.insert(author, 1, alias, false, null);
        } else {
            sessions.rename(latest, alias);
        }
        audit.record(owner, OwnerAction.SESSION_ALIAS_SET, author.value(), alias);
    }
}
