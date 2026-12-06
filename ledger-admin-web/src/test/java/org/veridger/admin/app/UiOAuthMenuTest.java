// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.veridger.admin.console.OAuthUiProperties;

/**
 * OAW-05, OAW-10: the menu asks {@link Ui#oauth()}, which is true only in console mode with the OAuth switch on; the error page
 * asks {@link Ui#signedIn()}.
 */
class UiOAuthMenuTest {

    private static final LedgerSourceProperties SOURCE = new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY);

    @Test
    @DisplayName("OAW-05: Ui.oauth() is true only in console mode with ledger.admin.oauth.enabled=true; off, or in setup mode "
            + "(even with the switch on) it is false")
    void oaw05_menuEntryOnlyWhenConsoleAndEnabled() {
        assertThat(new Ui(AdminMode.CONSOLE, SOURCE, settings(true)).oauth()).isTrue();
        assertThat(new Ui(AdminMode.CONSOLE, SOURCE, settings(false)).oauth()).isFalse();
        assertThat(new Ui(AdminMode.SETUP, SOURCE, settings(true)).oauth()).isFalse();
    }

    @Test
    @DisplayName("OAW-10: Ui.signedIn() is false without an authentication and for the anonymous one, true for a signed-in "
            + "browser")
    void oaw10_signedInOnlyForAnAuthenticatedBrowser() {
        Ui ui = new Ui(AdminMode.CONSOLE, SOURCE, settings(false));
        try {
            SecurityContextHolder.clearContext();
            assertThat(ui.signedIn()).isFalse();
            SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
                    List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
            assertThat(ui.signedIn()).isFalse();
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.unauthenticated("owner",
                    null));
            assertThat(ui.signedIn()).isFalse();
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("owner",
                    null, List.of(new SimpleGrantedAuthority("ROLE_OWNER"))));
            assertThat(ui.signedIn()).isTrue();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static OAuthUiProperties settings(boolean enabled) {
        return new OAuthUiProperties(enabled, "http://127.0.0.1:8765/mcp");
    }
}
