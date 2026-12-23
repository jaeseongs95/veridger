// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;

/**
 * OCV-09: with the OAuth surface of the admin web off (the default), neither the signed-in owner nor an anonymous
 * browser can make the admin web write anything of the authorization surface; the owner may register a client on the console
 * beforehand, and that is the one thing written. The shared context of {@link AdminTest} is
 * that installation; the context with the switch on is another one, with a schema of its own.
 */
@VeridgerKind("INT")
@AdminTest
class OAuthOffWritesNothingTest {

    /** The tables of the authorization surface: a client may be registered beforehand, nothing else is written while off. */
    private static final List<String> OAUTH_TABLES = List.of("oauth_auth_code", "oauth_refresh_token", "oauth_signing_key",
            "oauth_token_family");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private Map<String, Long> oauthState(String name) {
        Map<String, Long> state = new TreeMap<>();
        for (String table : OAUTH_TABLES) {
            state.put(table, jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single());
        }
        for (String counter : List.of("OAUTH_SIGNING_KEY", "OAUTH_AUTH_CODE")) {
            state.put(counter, jdbc.sql("SELECT issued_no FROM id_counter WHERE name = :name").param("name", counter)
                    .query(Long.class).single());
        }
        state.put("owner_audit OAUTH_* of the attempts", jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation LIKE "
                + "'OAUTH%' AND subject IN ('oc_x', 'f', 'k')").query(Long.class).single());
        state.put("clients named " + name, jdbc.sql("SELECT COUNT(*) FROM oauth_client WHERE client_name = :name")
                .param("name", name).query(Long.class).single());
        state.put("owner_audit OAUTH_CLIENT_ADDED " + name, jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation = "
                + "'OAUTH_CLIENT_ADDED' AND subject = :name").param("name", name).query(Long.class).single());
        return state;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7796")
    @Test
    @DisplayName("OCV-09: with ledger.admin.oauth.enabled unset, no OAuth page or form of the admin web, signed in or anonymous, writes anything of the authorization surface (no key, no code, no connection, no OAuth counter, no audit row); the one write is the owner's registration of a client beforehand on the console, one client and one audit row")
    void oauthOffWritesNothing() throws Exception {
        String name = "Off " + UUID.randomUUID();
        Map<String, Long> before = oauthState(name);
        assertThat(before).as("nothing of the authorization surface since the start").allSatisfy((what, count) ->
                assertThat(count).as(what).isZero());

        Browser owner = Browser.signedIn(mvc);
        Browser anonymous = new Browser(mvc);
        String csrf = owner.csrfOf("/projects");
        var fields = Form.of("clientId", "oc_x", "familyId", "f", "clientName", name, "confirmName", name,
                "redirectUrisText", "https://client.example.test/cb", "authMethod", "none", "decision", "approve",
                "keyId", "k");
        for (Browser browser : List.of(owner, anonymous)) {
            for (String page : new String[] {"/oauth", "/oauth/authorize?client_id=oc_x&response_type=code"
                    + "&redirect_uri=https%3A%2F%2Fclient.example.test%2Fcb&code_challenge=x&code_challenge_method=S256",
                    "/oauth/authorize/consent?client_id=oc_x", "/oauth/authorize/ready?handoff=h",
                    "/oauth/complete?handoff=h"}) {
                browser.perform(browser.get(page));
            }
        }
        for (String action : new String[] {"/oauth/clients", "/oauth/clients/revoke", "/oauth/grants/revoke",
                "/oauth/authorize/consent", "/oauth/keys/retire"}) {
            anonymous.perform(anonymous.form(action, fields, anonymous.csrfOf("/login")));
        }
        for (String action : new String[] {"/oauth/clients/revoke", "/oauth/grants/revoke", "/oauth/authorize/consent",
                "/oauth/keys/retire"}) {
            owner.perform(owner.form(action, fields, csrf));
        }
        assertThat(oauthState(name)).as("after the requests").isEqualTo(before);

        owner.perform(owner.form("/oauth/clients", fields, csrf)).andExpect(status().is3xxRedirection());
        Map<String, Long> registered = new TreeMap<>(before);
        registered.merge("clients named " + name, 1L, Long::sum);
        registered.merge("owner_audit OAUTH_CLIENT_ADDED " + name, 1L, Long::sum);
        assertThat(oauthState(name)).as("after a registration beforehand").isEqualTo(registered);
    }
}
