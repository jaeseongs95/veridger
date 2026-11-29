// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.Map;
import org.veridger.application.admin.SessionAliasService;
import org.veridger.domain.value.AuthorId;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** Gives each rendered page a consistent set of session display names with one database read. */
@Component
@RequestScope
public class SessionNames {

    private final SessionAliasService service;
    private Map<String, String> aliases;

    public SessionNames(SessionAliasService service) {
        this.service = service;
    }

    public String alias(String author) {
        if (!AuthorId.isSessionId(author)) {
            return null;
        }
        if (aliases == null) {
            aliases = service.aliases();
        }
        return aliases.get(author);
    }

    public String label(String author) {
        String alias = alias(author);
        return alias == null ? author : alias;
    }
}
