// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.FullAdminTest;

@VeridgerKind("INT")
@FullAdminTest
class OAuthTokenPolicyWebTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcClient jdbc;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7804")
    @Test
    @DisplayName("/oauth renders token lifetime settings in EN and KO, saves validated values with audit, and resets to config defaults")
    void tokenPolicyLifecycleAndLocalization() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        // 1. Default English page shows Token lifetimes section, effective-time rule, and server config badge.
        String enHtml = owner.perform(owner.get("/oauth")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(enHtml).contains("Token lifetimes");
        assertThat(enHtml).contains("Server config (local.yaml)");
        assertThat(enHtml).contains("without restarting the MCP server");
        assertThat(enHtml).contains("for=\"oauth-access-ttl\"");
        assertThat(enHtml).contains("for=\"oauth-refresh-ttl\"");

        // 2. Korean page shows localized labels and effective-time rule.
        String koHtml = owner.perform(owner.get("/oauth").header(HttpHeaders.ACCEPT_LANGUAGE, "ko"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(koHtml).contains("토큰 유효 시간");
        assertThat(koHtml).contains("MCP 서버를 재시작하지 않아도");

        String csrfToken = owner.csrfOf("/oauth");

        // 3. Invalid update (refresh <= access) is rejected with aria-invalid and does not touch DB.
        String invalidHtml = owner.perform(owner.form("/oauth/token-policy", Form.of(
                        "accessTokenTtl", "6h",
                        "refreshTokenTtl", "6h",
                        "shown", owner.shown("/oauth", "/oauth/token-policy")), csrfToken))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString();
        assertThat(invalidHtml).contains("aria-invalid=\"true\"");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_token_policy WHERE id = 1 AND access_ttl_seconds IS NULL AND refresh_ttl_seconds IS NULL")
                .query(Integer.class).single()).isEqualTo(1);

        // 4. Valid update persists DB override and writes OAUTH_TTL_SET owner audit row.
        owner.perform(owner.form("/oauth/token-policy", Form.of(
                        "accessTokenTtl", "2h",
                        "refreshTokenTtl", "45d",
                        "shown", owner.shown("/oauth", "/oauth/token-policy")), csrfToken))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/oauth?limit=50"));

        assertThat(jdbc.sql("SELECT access_ttl_seconds FROM oauth_token_policy WHERE id = 1")
                .query(Integer.class).single()).isEqualTo(7200);
        assertThat(jdbc.sql("SELECT refresh_ttl_seconds FROM oauth_token_policy WHERE id = 1")
                .query(Integer.class).single()).isEqualTo(45 * 86400);
        String auditDetail = jdbc.sql("SELECT detail FROM owner_audit WHERE operation = 'OAUTH_TTL_SET' ORDER BY id DESC")
                .query(String.class).list().getFirst();
        assertThat(auditDetail).isEqualTo("old=config-default new=2h/45d");

        // 5. Re-loading /oauth shows Database override badge and Reset form; resetting restores null override.
        String updatedHtml = owner.perform(owner.get("/oauth")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(updatedHtml).contains("Database override");
        owner.perform(owner.form("/oauth/token-policy/reset", Form.of("returnTo", "/oauth?limit=50",
                        "shown", Browser.shownIn(updatedHtml, "/oauth/token-policy/reset")), csrfToken))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/oauth?limit=50"));

        assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_token_policy WHERE id = 1 AND access_ttl_seconds IS NULL AND refresh_ttl_seconds IS NULL")
                .query(Integer.class).single()).isEqualTo(1);
        String resetAudit = jdbc.sql("SELECT detail FROM owner_audit WHERE operation = 'OAUTH_TTL_SET' ORDER BY id DESC")
                .query(String.class).list().getFirst();
        assertThat(resetAudit).isEqualTo("old=2h/45d new=config-default");
    }
}
