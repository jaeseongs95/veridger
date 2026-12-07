// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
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

    /**
     * Whether the menu has the OAuth console: in every console, whether the OAuth surface is on or not, so the owner can find
     * it and read how to switch it on (setup mode has no console at all).
     */
    public boolean oauth() {
        return console();
    }

    /** Whether the OAuth surface of the admin web is on ({@code ledger.admin.oauth.enabled}, console mode only). */
    public boolean oauthEnabled() {
        return console() && oauth.enabled();
    }

    /**
     * Whether the request comes from a signed-in browser. The error page asks it: a browser that is not signed in (one that
     * followed the public OAuth entry, for example) gets the page without the menu of the console and without sign-out.
     */
    public boolean signedIn() {
        Authentication who = SecurityContextHolder.getContext().getAuthentication();
        return who != null && who.isAuthenticated() && !(who instanceof AnonymousAuthenticationToken);
    }
}
