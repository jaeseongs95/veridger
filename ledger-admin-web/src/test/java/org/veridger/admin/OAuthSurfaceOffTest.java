// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.endsWith;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.admin.console.OAuthAuthorizeController;
import org.veridger.admin.console.OAuthClientsController;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;

/**
 * OAW-01 .. OAW-03: the OAuth surface of the admin web is off unless {@code ledger.admin.oauth.enabled} is set. The shared
 * admin test context has no such setting, so it is the default installation: no OAuth route, no anonymous access to the
 * authorization entry and no menu entry. The context with the switch on is {@link OAuthAdminWebFlowTest}.
 */
@AdminTest
class OAuthSurfaceOffTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("OAW-01: by default ledger.admin.oauth.enabled is false and no controller of the OAuth surface exists; "
            + "every OAuth route, read or write, answers 404 to the signed-in owner")
    void oaw01_routesDoNotExistByDefault() throws Exception {
        assertThat(context.getBeanNamesForType(OAuthAuthorizeController.class)).isEmpty();
        assertThat(context.getBeanNamesForType(OAuthClientsController.class)).isEmpty();

        Browser owner = Browser.signedIn(mvc);
        String csrf = owner.csrfOf("/projects");
        for (String page : new String[] {"/oauth", "/oauth/authorize?client_id=oc_x&response_type=code",
                "/oauth/authorize/consent?client_id=oc_x", "/oauth/authorize/ready?handoff=h", "/oauth/complete?handoff=h"}) {
            owner.perform(owner.get(page)).andExpect(status().isNotFound());
        }
        for (String action : new String[] {"/oauth/clients", "/oauth/clients/revoke", "/oauth/grants/revoke",
                "/oauth/authorize/consent"}) {
            owner.perform(owner.form(action, Form.of("clientId", "oc_x", "familyId", "f", "clientName", "n",
                    "redirectUrisText", "https://a.example/cb", "decision", "approve"), csrf))
                    .andExpect(status().isNotFound());
        }
    }

    @Test
    @DisplayName("OAW-02: by default the security chain opens nothing of OAuth to an anonymous browser: "
            + "GET /oauth/authorize goes to the sign-in page like any other page of the console")
    void oaw02_anonymousEntryIsNotOpenedByDefault() throws Exception {
        Browser anonymous = new Browser(mvc);
        anonymous.perform(anonymous.get("/oauth/authorize").param("client_id", "oc_x").param("response_type", "code"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string(HttpHeaders.LOCATION, endsWith("/login")));
    }

    @Test
    @DisplayName("OAW-03: by default the menu of the console has no OAuth entry")
    void oaw03_menuHidesOAuthByDefault() throws Exception {
        Browser owner = Browser.signedIn(mvc);
        String html = owner.perform(owner.get("/projects")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(html).contains("id=\"sidebar\"").contains("href=\"/grants\"").doesNotContain("href=\"/oauth\"");
    }
}
