// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Map;
import org.veridger.application.admin.GrantService.GrantCommand;
import org.veridger.database.repository.SessionAliasRepository;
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

    private final SessionAliasRepository aliases;
    private final GrantService grants;
    private final OwnerAuditWriter audit;

    public SessionAliasService(SessionAliasRepository aliases, GrantService grants, OwnerAuditWriter audit) {
        this.aliases = aliases;
        this.grants = grants;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public Map<String, String> aliases() {
        return aliases.aliases();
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
        // Acquire the same last counter lock as grants before writing a session alias.
        audit.record(owner, OwnerAction.SESSION_ALIAS_SET, author.value(), alias);
        aliases.save(author, alias);
    }
}
