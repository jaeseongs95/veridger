// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.admin.support.AdminTest;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;

/**
 * OCV-09: with the OAuth surface of the admin web off (the default), neither the signed-in owner nor an anonymous
 * browser can make the admin web write anything of OAuth: every OAuth route, read or write, leaves the OAuth tables
 * empty, the OAuth counters at 0 and the owner audit without an OAuth row. The shared context of {@link AdminTest} is
 * that installation; the context with the switch on is another one, with a schema of its own.
 */
@AdminTest
class OAuthOffWritesNothingTest {

    private static final List<String> OAUTH_TABLES = List.of("oauth_auth_code", "oauth_client", "oauth_refresh_token",
            "oauth_signing_key", "oauth_token_family");

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    private Map<String, Long> oauthState() {
        Map<String, Long> state = new TreeMap<>();
        for (String table : OAUTH_TABLES) {
            state.put(table, jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single());
        }
        for (String counter : List.of("OAUTH_SIGNING_KEY", "OAUTH_AUTH_CODE")) {
            state.put(counter, jdbc.sql("SELECT issued_no FROM id_counter WHERE name = :name").param("name", counter)
                    .query(Long.class).single());
        }
        state.put("owner_audit OAUTH_*", jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation LIKE 'OAUTH%'")
                .query(Long.class).single());
        return state;
    }

    @Test
    @DisplayName("OCV-09: with ledger.admin.oauth.enabled unset, every OAuth page and form of the admin web, signed in or anonymous, leaves every OAuth table empty, the OAuth counters at 0 and no OAuth owner audit row")
    void oauthOffWritesNothing() throws Exception {
        Map<String, Long> untouched = new TreeMap<>();
        OAUTH_TABLES.forEach(table -> untouched.put(table, 0L));
        untouched.put("OAUTH_SIGNING_KEY", 0L);
        untouched.put("OAUTH_AUTH_CODE", 0L);
        untouched.put("owner_audit OAUTH_*", 0L);
        assertThat(oauthState()).as("after the start").isEqualTo(untouched);

        Browser owner = Browser.signedIn(mvc);
        Browser anonymous = new Browser(mvc);
        String csrf = owner.csrfOf("/projects");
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
            owner.perform(owner.form(action, Form.of("clientId", "oc_x", "familyId", "f", "clientName", "Off",
                    "redirectUrisText", "https://client.example.test/cb", "decision", "approve", "keyId", "k"), csrf));
        }

        assertThat(oauthState()).as("after the requests").isEqualTo(untouched);
    }
}
