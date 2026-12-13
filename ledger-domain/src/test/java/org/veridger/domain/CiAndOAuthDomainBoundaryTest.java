// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.model.OAuthKeyRequest;
import org.veridger.domain.model.OAuthPendingConsent;
import org.veridger.domain.model.OAuthSetting;
import org.veridger.domain.model.OidcClaimRule;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.AuthorId;

/**
 * Domain boundary and invariant tests for CI upload tokens, OIDC trust policies, OIDC exchange credentials,
 * pending OAuth consents, runtime OAuth settings, and signing-key rotation requests.
 */
class CiAndOAuthDomainBoundaryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");
    private static final Instant T_EXP = T0.plusSeconds(3600);

    @Test
    @DisplayName("OidcTrustPolicy validates binary flags, normalizes null rules, and derives ci-oidc authorId")
    void oidcTrustPolicyBoundaries() {
        OidcTrustPolicy inactive = new OidcTrustPolicy("tp_1", "DEMO", "CI", "https://idp.example", "veridger:demo",
                "repo:acme/*", null, 0, 0, null, null, OidcTrustState.PAUSED, 1L, "passkey:owner", T0,
                "passkey:owner", T0);
        assertThat(inactive.claimRules()).isEmpty();
        assertThat(inactive.allowsSync()).isFalse();
        assertThat(inactive.allowsPrivateJwks()).isFalse();
        assertThat(inactive.isActive()).isFalse();
        assertThat(inactive.authorId()).isEqualTo(AuthorId.of("ci-oidc:tp_1"));

        OidcClaimRule protectedRule = new OidcClaimRule("ref", OidcClaimMatch.EXACT, "refs/heads/main", 1);
        OidcTrustPolicy active = new OidcTrustPolicy("tp_2", "DEMO", "Main", "https://idp.example", "veridger:demo",
                "repo:acme/*", List.of(protectedRule), 1, 1, "ref", "sha", OidcTrustState.ACTIVE, 2L,
                "passkey:owner", T0, "passkey:owner", T0);
        assertThat(active.claimRules()).containsExactly(protectedRule);
        assertThat(active.allowsSync()).isTrue();
        assertThat(active.allowsPrivateJwks()).isTrue();
        assertThat(active.isActive()).isTrue();

        assertThatThrownBy(() -> new OidcTrustPolicy("tp_bad", "DEMO", "Bad", "https://idp.example", "veridger:demo",
                "repo:acme/*", List.of(), 2, 0, null, null, OidcTrustState.ACTIVE, 0L, "owner", T0, "owner", T0))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new OidcTrustPolicy("tp_bad", "DEMO", "Bad", "https://idp.example", "veridger:demo",
                "repo:acme/*", List.of(), -1, 0, null, null, OidcTrustState.ACTIVE, 0L, "owner", T0, "owner", T0))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new OidcTrustPolicy("tp_bad", "DEMO", "Bad", "https://idp.example", "veridger:demo",
                "repo:acme/*", List.of(), 0, 2, null, null, OidcTrustState.ACTIVE, 0L, "owner", T0, "owner", T0))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new OidcTrustPolicy("tp_bad", "DEMO", "Bad", "https://idp.example", "veridger:demo",
                "repo:acme/*", List.of(), 0, -1, null, null, OidcTrustState.ACTIVE, 0L, "owner", T0, "owner", T0))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    @DisplayName("CiToken enforces expiry and revocation boundaries for isRevoked, isExpired, and isLive")
    void ciTokenBoundaries() {
        CiToken live = new CiToken("ct_1", "DEMO", "ms_1", "nightly", "vdu_12345678", "hash", CiToken.UPLOAD_SCOPE,
                "passkey:owner", T0, T_EXP, null, null, null);
        assertThat(live.isRevoked()).isFalse();
        assertThat(live.isExpired(T_EXP.minusSeconds(1))).isFalse();
        assertThat(live.isExpired(T_EXP)).isTrue();
        assertThat(live.isExpired(T_EXP.plusSeconds(1))).isTrue();
        assertThat(live.isLive(T_EXP.minusSeconds(1))).isTrue();
        assertThat(live.isLive(T_EXP)).isFalse();
        assertThat(live.authorId()).isEqualTo(AuthorId.of("ci:ct_1"));

        CiToken revoked = new CiToken("ct_2", "DEMO", null, "revoked", "vdu_87654321", "hash2", CiToken.UPLOAD_SCOPE,
                "passkey:owner", T0, T_EXP, null, T0.plusSeconds(60), "passkey:owner");
        assertThat(revoked.isRevoked()).isTrue();
        assertThat(revoked.isLive(T0.plusSeconds(10))).isFalse();
    }

    @Test
    @DisplayName("CiExchangeToken enforces expiry, revocation, and upload-vs-sync scope boundaries")
    void ciExchangeTokenBoundaries() {
        CiExchangeToken liveSync = new CiExchangeToken("cx_1", "tp_1", "DEMO", "h1", CiExchangeToken.UPLOAD_AND_SYNC,
                "repo:acme/app", "refs/heads/main", "abc123", T0, T_EXP, null);
        assertThat(liveSync.isLive(T_EXP.minusSeconds(1))).isTrue();
        assertThat(liveSync.isLive(T_EXP)).isFalse();
        assertThat(liveSync.allowsSync()).isTrue();
        assertThat(liveSync.authorId()).isEqualTo(AuthorId.of("ci-oidc:tp_1"));

        CiExchangeToken revokedUpload = new CiExchangeToken("cx_2", "tp_1", "DEMO", "h2", CiExchangeToken.UPLOAD_ONLY,
                "repo:acme/app", null, null, T0, T_EXP, T0.plusSeconds(10));
        assertThat(revokedUpload.isLive(T0.plusSeconds(5))).isFalse();
        assertThat(revokedUpload.allowsSync()).isFalse();
    }

    @Test
    @DisplayName("OAuthSetting validates dcrEnabledFlag in {null, 0, 1} and normalizes null host lists")
    void oauthSettingBoundaries() {
        OAuthSetting defaults = OAuthSetting.defaults();
        assertThat(defaults.opState()).isEqualTo(OAuthOperationalState.ON);
        assertThat(defaults.dcrEnabledFlag()).isNull();
        assertThat(defaults.dcrRedirectHosts()).isEmpty();

        OAuthSetting nullHosts = new OAuthSetting(OAuthOperationalState.PAUSED, 0, 10, 900, null, "owner", T0);
        assertThat(nullHosts.dcrRedirectHosts()).isEmpty();

        OAuthSetting enabled = new OAuthSetting(OAuthOperationalState.ON, 1, 50, 3600, List.of("app.example"),
                "owner", T0);
        assertThat(enabled.dcrRedirectHosts()).containsExactly("app.example");

        assertThatThrownBy(() -> new OAuthSetting(OAuthOperationalState.ON, 2, null, null, List.of(), null, null))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> new OAuthSetting(OAuthOperationalState.ON, -1, null, null, List.of(), null, null))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    @DisplayName("OAuthPendingConsent and OAuthKeyRequest distinguish live/pending from expired/consumed/fulfilled")
    void pendingConsentAndKeyRequestBoundaries() {
        OAuthPendingConsent live = new OAuthPendingConsent("ocn_1", "oc_1", "passkey:owner",
                "http://127.0.0.1:8080/cb", "st", "challenge", "https://mcp.example/mcp", "mcp:tools",
                T0, T_EXP, null);
        assertThat(live.isLive(T_EXP.minusSeconds(1))).isTrue();
        assertThat(live.isLive(T_EXP)).isFalse();

        OAuthPendingConsent consumed = new OAuthPendingConsent("ocn_2", "oc_1", "passkey:owner",
                "http://127.0.0.1:8080/cb", null, "challenge", "https://mcp.example/mcp", "mcp:tools",
                T0, T_EXP, T0.plusSeconds(30));
        assertThat(consumed.isLive(T0.plusSeconds(10))).isFalse();

        OAuthKeyRequest pending = new OAuthKeyRequest("kr_1", "passkey:owner", T0, null, null, "quarterly");
        assertThat(pending.isPending()).isTrue();

        OAuthKeyRequest fulfilled = new OAuthKeyRequest("kr_2", "passkey:owner", T0, T0.plusSeconds(60), "k_new", null);
        assertThat(fulfilled.isPending()).isFalse();
    }
}
