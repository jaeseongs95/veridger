// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.console.OAuthAuthorizeController;
import org.veridger.admin.console.OAuthClientsController;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;

/**
 * OAW-01 to OAW-03: the OAuth authorization surface of the admin web is off unless {@code ledger.admin.oauth.enabled} is set.
 * The shared admin test context has no such setting, so it is the default installation: no authorization or consent route
 * and no anonymous access to the authorization entry; the console page of the owner and its menu entry are there and say that
 * OAuth is off. The context with the switch on is {@link OAuthAdminWebFlowTest}.
 */
@VeridgerKind("INT")
@AdminTest
class OAuthSurfaceOffTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ApplicationContext context;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7801")
    @Test
    @DisplayName("OAW-01: by default ledger.admin.oauth.enabled is false and the authorization controller does not exist: "
            + "every authorization and consent route, read or write, answers 404 to the signed-in owner; the console page is "
            + "there for the owner only, says that OAuth is off, how to switch it on and how to check the MCP server")
    void oaw01_routesDoNotExistByDefault() throws Exception {
        assertThat(context.getBeanNamesForType(OAuthAuthorizeController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(OAuthClientsController.class)).hasSize(1);
        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects");
        for (String page : new String[] {"/oauth/authorize?client_id=oc_x&response_type=code",
                "/oauth/authorize/consent?client_id=oc_x", "/oauth/authorize/ready?handoff=h", "/oauth/complete?handoff=h"}) {
            owner.perform(owner.get(page)).andExpect(status().isNotFound());
        }
        owner.perform(owner.form("/oauth/authorize/consent", Form.of("clientId", "oc_x", "decision", "approve"), csrf))
                .andExpect(status().isNotFound());

        String console = owner.perform(owner.get("/oauth")).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andReturn().getResponse().getContentAsString();
        assertThat(console).contains("<code>ledger.admin.oauth.enabled=false</code>", "How to switch OAuth on",
                "You can register clients now; they can connect once OAuth is on.",
                "Cannot be checked from the admin web",
                "curl -s http://127.0.0.1:8765/.well-known/oauth-authorization-server",
                "data-modal-open=\"modal-register-client\"", "action=\"/oauth/clients\"");
        String korean = owner.perform(owner.get("/oauth").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(korean).contains("OAuth를 켜는 방법", "관리 웹에서 확인할 수 없습니다");

        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/oauth")).andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7802")
    @Test
    @DisplayName("OAW-02: by default the security chain opens nothing of OAuth to an anonymous browser: "
            + "GET /oauth/authorize goes to the sign-in page like any other page of the console")
    void oaw02_anonymousEntryIsNotOpenedByDefault() throws Exception {
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/oauth/authorize").param("client_id", "oc_x").param("response_type", "code"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7803")
    @Test
    @DisplayName("OAW-03: by default the menu of the console has the OAuth entry too")
    void oaw03_menuShowsOAuthByDefault() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get("/projects")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("id=\"sidebar\"").contains("href=\"/grants\"").contains("href=\"/oauth\"");
    }
}
