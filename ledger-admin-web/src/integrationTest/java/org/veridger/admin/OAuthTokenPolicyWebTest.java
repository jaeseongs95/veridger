// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.test.web.servlet.MockMvc;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.Browser;
import org.veridger.admin.support.Browser.Form;
import org.veridger.admin.support.FullAdminTest;
import org.veridger.admin.support.Page;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.testing.TestOwners;
import org.veridger.testplatform.database.StoredRows;
import org.veridger.testplatform.database.TestSql;

@VeridgerKind("INT")
@FullAdminTest
@RequiredArgsConstructor
// alone: the token policy is one for the whole server, and every test resets it
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
class OAuthTokenPolicyWebTest {

    private final MockMvc mvc;

    private final TestSql jdbc;

    private final OAuthTokenPolicyService tokens;

    /** The classes of this context share its database; also a test that failed half way leaves the configured lifetimes. */
    @AfterEach
    void restoreTheTokenPolicy() {
        tokens.resetPolicy(tokens.currentStoredPolicy().shown(), TestOwners.OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7804")
    @Test
    @DisplayName("/oauth is given the token lifetime settings, saves validated values with audit, and resets to config defaults")
    void tokenPolicyLifecycleAndLocalization() throws Exception {
        Browser owner = Browser.signedIn(mvc);

        // 1. The page says that the lifetimes come from the server configuration, and gives their ranges
        Page initial = owner.page("/oauth");
        assertThat(initial.flag("/tokenPolicy/overridden")).isFalse();
        assertThat(initial.text("/tokenPolicyAccessRange")).isNotBlank();
        assertThat(initial.text("/tokenPolicyRefreshRange")).isNotBlank();

        String csrfToken = initial.csrf();

        // 2. Invalid update (refresh <= access) names the input and does not touch the DB.
        Page invalid = Page.of(owner.perform(owner.form("/oauth/token-policy", Form.of(
                        "accessTokenTtl", "6h",
                        "refreshTokenTtl", "6h",
                        "shown", shownLifetimes(owner)), csrfToken))
                .andExpect(status().isBadRequest()));
        assertThat(invalid.fieldErrors()).isNotEmpty();
        assertThat(invalid.fieldErrors().keySet()).isSubsetOf("accessTokenTtl", "refreshTokenTtl");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_token_policy WHERE id = 1 AND access_ttl_seconds IS NULL AND refresh_ttl_seconds IS NULL")
                .query(Integer.class).single()).isEqualTo(1);

        // 3. Valid update persists DB override and writes OAUTH_TTL_SET owner audit row.
        owner.perform(owner.form("/oauth/token-policy", Form.of(
                        "accessTokenTtl", "2h",
                        "refreshTokenTtl", "45d",
                        "shown", shownLifetimes(owner)), csrfToken))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/oauth?limit=25"));

        assertThat(jdbc.sql("SELECT access_ttl_seconds FROM oauth_token_policy WHERE id = 1")
                .query(Integer.class).single()).isEqualTo(7200);
        assertThat(jdbc.sql("SELECT refresh_ttl_seconds FROM oauth_token_policy WHERE id = 1")
                .query(Integer.class).single()).isEqualTo(45 * 86400);
        String auditDetail = jdbc.sql("SELECT detail FROM owner_audit WHERE operation = 'OAUTH_TTL_SET' ORDER BY id DESC")
                .query(String.class).list().getFirst();
        assertThat(auditDetail).isEqualTo("old=config-default new=2h/45d");

        // 4. Re-loading /oauth says that the lifetimes are overridden; resetting restores the null override.
        Page updated = owner.page("/oauth");
        assertThat(updated.flag("/tokenPolicy/overridden")).isTrue();
        owner.perform(owner.form("/oauth/token-policy/reset", Form.of("returnTo", "/oauth?limit=25",
                        "shown", Objects.requireNonNull(updated.text("/tokenPolicyForm/shown"))), csrfToken))
                .andExpect(status().is3xxRedirection())
                .andExpect(redirectedUrl("/oauth?limit=25"));

        assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_token_policy WHERE id = 1 AND access_ttl_seconds IS NULL AND refresh_ttl_seconds IS NULL")
                .query(Integer.class).single()).isEqualTo(1);
        String resetAudit = jdbc.sql("SELECT detail FROM owner_audit WHERE operation = 'OAUTH_TTL_SET' ORDER BY id DESC")
                .query(String.class).list().getFirst();
        assertThat(resetAudit).isEqualTo("old=2h/45d new=config-default");
    }

    /** What the lifetime form sends as shown: the fingerprint of the values the page showed. */
    private static String shownLifetimes(Browser owner) throws Exception {
        return Objects.requireNonNull(owner.page("/oauth").text("/tokenPolicyForm/shown"));
    }
}
