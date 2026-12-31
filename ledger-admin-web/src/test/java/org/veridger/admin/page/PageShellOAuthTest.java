// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.page;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.AdminTestBeans;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerSourceProperties;
import org.veridger.admin.console.OAuthUiProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * OAW-05, OAW-10: what every page is told about the menu. The menu of the console has the OAuth entry whether the OAuth switch
 * is on or not (the page of the console says which), {@code oauthEnabled} is true only in console mode with the switch on, and
 * the error page is told whether the browser is signed in.
 */
@VeridgerKind("UNIT")
class PageShellOAuthTest {

    @AutoClose
    private final AdminTestBeans beans = new AdminTestBeans();

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5990")
    @Test
    @DisplayName("OAW-05: every page is told of the console, whose menu has the OAuth entry, with ledger.admin.oauth.enabled on or "
            + "off and not in setup mode; oauthEnabled is true only in console mode with the switch on")
    void oaw05_menuEntryInEveryConsole() {
        assertThat(told(AdminMode.CONSOLE, true)).containsEntry("console", true).containsEntry("oauthEnabled", true);
        assertThat(told(AdminMode.CONSOLE, false)).containsEntry("console", true).containsEntry("oauthEnabled", false);
        assertThat(told(AdminMode.SETUP, true)).containsEntry("console", false).containsEntry("oauthEnabled", false);
        assertThat(told(AdminMode.SETUP, false)).containsEntry("console", false).containsEntry("oauthEnabled", false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5991")
    @Test
    @DisplayName("OAW-10: a page is told signedIn false without an authentication and for the anonymous one, true for a signed-in "
            + "browser")
    void oaw10_signedInOnlyForAnAuthenticatedBrowser() {
        try {
            SecurityContextHolder.clearContext();
            assertThat(told(AdminMode.CONSOLE, false)).containsEntry("signedIn", false);
            SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
                    List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
            assertThat(told(AdminMode.CONSOLE, false)).containsEntry("signedIn", false);
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.unauthenticated("owner",
                    null));
            assertThat(told(AdminMode.CONSOLE, false)).containsEntry("signedIn", false);
            SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("owner",
                    null, List.of(new SimpleGrantedAuthority("ROLE_OWNER"))));
            assertThat(told(AdminMode.CONSOLE, false)).containsEntry("signedIn", true);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    /** What the error page is told, which reads nothing from the database. */
    private Map<String, @Nullable Object> told(AdminMode mode, boolean oauth) {
        PageShell shell = beans.open(givens -> {
            givens.registerBean(AdminMode.class, () -> mode);
            givens.registerBean(LedgerSourceProperties.class,
                    () -> new LedgerSourceProperties(LedgerSourceProperties.PUBLIC_REPOSITORY));
            givens.registerBean(OAuthUiProperties.class, () -> new OAuthUiProperties(oauth, "http://127.0.0.1:8765/mcp"));
            givens.registerBean(ServerProperties.class, ServerProperties::new);
            givens.registerBean(BuildProperties.class, () -> new BuildProperties(new Properties()));
        }, AdminTestBeans.Shell.class).getBean(PageShell.class);
        return shell.of(PageShell.ERROR_PAGE, JsonMapper.shared().createObjectNode(), new MockHttpServletRequest(), Locale.ENGLISH);
    }
}
