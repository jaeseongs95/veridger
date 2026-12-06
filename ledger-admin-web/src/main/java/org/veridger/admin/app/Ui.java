// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import org.springframework.stereotype.Component;
import org.veridger.admin.console.OAuthUiProperties;

/** What the page templates ask about the application (the navigation differs in setup mode). */
@Component("ui")
public class Ui {

    private final AdminMode mode;
    private final LedgerSourceProperties source;
    private final OAuthUiProperties oauth;

    public Ui(AdminMode mode, LedgerSourceProperties source, OAuthUiProperties oauth) {
        this.mode = mode;
        this.source = source;
        this.oauth = oauth;
    }

    /** Where the source code is offered (the link in the footer of every page, AGPL section 13). */
    public String sourceUrl() {
        return source.url();
    }

    public boolean console() {
        return mode == AdminMode.CONSOLE;
    }

    public boolean setup() {
        return mode == AdminMode.SETUP;
    }

    /** Whether the OAuth screens exist ({@code ledger.admin.oauth.enabled}, console mode only): the menu shows them only then. */
    public boolean oauth() {
        return console() && oauth.enabled();
    }
}
