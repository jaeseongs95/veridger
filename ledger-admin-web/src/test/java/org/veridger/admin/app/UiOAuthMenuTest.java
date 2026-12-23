// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.OAuthUiProperties;
import org.veridger.admin.web.ViewModeService;

/**
 * OAW-05, OAW-10: the menu asks {@link Ui#oauth()}, which is true in console mode whether the OAuth switch is on or not (the
 * console page says which); {@link Ui#oauthEnabled()} is true only in console mode with the switch on; the error page asks
 * {@link Ui#signedIn()}.
 */
@VeridgerKind("UNIT")
class UiOAuthMenuTest {

    private static final LedgerSourceProperties SOURCE = new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY);
    private static final ViewModeService VIEW_MODES = new ViewModeService(new ServerProperties());

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5990")
    @Test
    @DisplayName("OAW-05: Ui.oauth() (the menu entry) is true in console mode with ledger.admin.oauth.enabled on or off and false "
            + "in setup mode; Ui.oauthEnabled() is true only in console mode with the switch on")
    void oaw05_menuEntryInEveryConsole() {
        assertThat(new Ui(AdminMode.CONSOLE, SOURCE, settings(true), VIEW_MODES).oauth()).isTrue();
        assertThat(new Ui(AdminMode.CONSOLE, SOURCE, settings(false), VIEW_MODES).oauth()).isTrue();
        assertThat(new Ui(AdminMode.SETUP, SOURCE, settings(true), VIEW_MODES).oauth()).isFalse();
        assertThat(new Ui(AdminMode.SETUP, SOURCE, settings(false), VIEW_MODES).oauth()).isFalse();
        assertThat(new Ui(AdminMode.CONSOLE, SOURCE, settings(true), VIEW_MODES).oauthEnabled()).isTrue();
        assertThat(new Ui(AdminMode.CONSOLE, SOURCE, settings(false), VIEW_MODES).oauthEnabled()).isFalse();
        assertThat(new Ui(AdminMode.SETUP, SOURCE, settings(true), VIEW_MODES).oauthEnabled()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5991")
    @Test
    @DisplayName("OAW-10: Ui.signedIn() is false without an authentication and for the anonymous one, true for a signed-in "
            + "browser")
    void oaw10_signedInOnlyForAnAuthenticatedBrowser() {
        Ui ui = new Ui(AdminMode.CONSOLE, SOURCE, settings(false), VIEW_MODES);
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
