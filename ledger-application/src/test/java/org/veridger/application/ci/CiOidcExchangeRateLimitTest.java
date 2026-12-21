// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.ci.OidcJwtVerifier.OidcJwsAlgorithm;
import org.veridger.application.ci.OidcJwtVerifier.ParsedJwt;
import org.veridger.application.ci.OidcJwtVerifier.VerifiedToken;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.OidcJtiRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.database.repository.OidcTrustRepository.PolicyRow;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.JsonDocument;

/** The rate limit of the OIDC exchange counts only tokens that a trust policy verified (per policy, no limit per address). */
class CiOidcExchangeRateLimitTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final String ISSUER = "https://idp.example";

    private final OidcTrustService trustService = mock(OidcTrustService.class);
    private final OidcTrustRepository trusts = mock(OidcTrustRepository.class);
    private final OidcJwtVerifier verifier = mock(OidcJwtVerifier.class);
    private final OidcJtiRepository jtis = mock(OidcJtiRepository.class);
    private final CiOidcExchangeService service = new CiOidcExchangeService(
            new CiOidcExchangeSteps(trustService, trusts, jtis, mock(CiExchangeTokenRepository.class)), verifier,
            Clock.fixed(NOW, ZoneOffset.UTC));

    private static OidcTrustPolicy policy(String id) {
        return new OidcTrustPolicy(id, "DEMO", "P", ISSUER, "aud", "repo:acme/*", List.of(), 0, 0, null, null,
                OidcTrustState.ACTIVE, 0L, "passkey:owner", NOW, "passkey:owner", NOW);
    }

    private static ParsedJwt token(String signature) {
        return new ParsedJwt(OidcJwsAlgorithm.RS256, "k1", "a.b", signature, Map.of("iss", ISSUER));
    }

    private void live(OidcTrustPolicy policy) {
        when(trusts.findById(policy.id())).thenReturn(Optional.of(new PolicyRow(policy.id(), "DEMO", "P", ISSUER, "aud",
                "repo:acme/*", JsonDocument.of("[]"), 0, 0, null, null, OidcTrustState.ACTIVE, 0L, "passkey:owner", NOW,
                "passkey:owner", NOW)));
        when(jtis.consume(eq(policy.id()), any(), any(), any())).thenReturn(true);
    }

    @Test
    @DisplayName("forged tokens that no policy verifies do not use up the limit of the policy: the next real exchange is issued")
    void forgedTokensDoNotUseUpTheLimit() {
        OidcTrustPolicy policy = policy("tp_a");
        live(policy);
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(policy));
        ParsedJwt forged = token("forged");
        ParsedJwt real = token("real");
        when(verifier.parseStructure("forged")).thenReturn(Optional.of(forged));
        when(verifier.parseStructure("real")).thenReturn(Optional.of(real));
        when(verifier.verifyAgainst(forged, policy)).thenReturn(Optional.empty());
        when(verifier.verifyAgainst(real, policy))
                .thenReturn(Optional.of(new VerifiedToken("repo:acme/a", null, null, "jti", NOW.plusSeconds(600))));

        for (int i = 0; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE * 2; i++) {
            assertThatThrownBy(() -> service.exchange("DEMO", "forged", 900)).isInstanceOfSatisfying(TrustException.class,
                    e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_REJECTED));
        }
        assertThat(service.exchange("DEMO", "real", 900).trustId()).isEqualTo("tp_a");

        // the verified exchanges are what the limit counts
        for (int i = 1; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE; i++) {
            service.exchange("DEMO", "real", 900);
        }
        assertThatThrownBy(() -> service.exchange("DEMO", "real", 900)).isInstanceOfSatisfying(TrustException.class,
                e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED));
    }

    @Test
    @DisplayName("the replays of a leaked token, whose jti is used already, do not use up the limit of the policy")
    void replaysOfAUsedJtiDoNotUseUpTheLimit() {
        OidcTrustPolicy policy = policy("tp_a");
        live(policy);
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(policy));
        ParsedJwt real = token("real");
        when(verifier.parseStructure("real")).thenReturn(Optional.of(real));
        when(verifier.verifyAgainst(real, policy))
                .thenReturn(Optional.of(new VerifiedToken("repo:acme/a", null, null, "jti", NOW.plusSeconds(600))));
        int replays = CiOidcExchangeService.RATE_LIMIT_PER_MINUTE * 2;
        int[] calls = {0};
        when(jtis.consume(eq(policy.id()), any(), any(), any())).thenAnswer(ignored -> ++calls[0] > replays);

        for (int i = 0; i < replays; i++) {
            assertThatThrownBy(() -> service.exchange("DEMO", "real", 900)).isInstanceOfSatisfying(TrustException.class,
                    e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_REJECTED));
        }
        for (int i = 0; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE; i++) {
            assertThat(service.exchange("DEMO", "real", 900).trustId()).isEqualTo("tp_a");
        }
        assertThatThrownBy(() -> service.exchange("DEMO", "real", 900)).isInstanceOfSatisfying(TrustException.class,
                e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED));
    }

    @Test
    @DisplayName("the windows of at most MAX_TRACKED_POLICIES policies are kept: another policy waits for the next minute, and no live window is reset")
    void manyPoliciesDoNotResetALiveWindow() {
        OidcTrustPolicy busy = policy("tp_busy");
        live(busy);
        ParsedJwt real = token("real");
        when(verifier.parseStructure("real")).thenReturn(Optional.of(real));
        VerifiedToken verified = new VerifiedToken("repo:acme/a", null, null, "jti", NOW.plusSeconds(600));
        when(verifier.verifyAgainst(eq(real), any())).thenReturn(Optional.of(verified));
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(busy));
        for (int i = 0; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE; i++) {
            service.exchange("DEMO", "real", 900);
        }
        for (int i = 1; i < CiOidcExchangeService.MAX_TRACKED_POLICIES; i++) {
            OidcTrustPolicy other = policy("tp_o" + i);
            live(other);
            when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(other));
            service.exchange("DEMO", "real", 900);
        }
        assertThat(service.trackedPolicies()).isEqualTo(CiOidcExchangeService.MAX_TRACKED_POLICIES);
        OidcTrustPolicy late = policy("tp_late");
        live(late);
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(late));
        assertThatThrownBy(() -> service.exchange("DEMO", "real", 900)).isInstanceOfSatisfying(TrustException.class,
                e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED));
        assertThat(service.trackedPolicies()).isEqualTo(CiOidcExchangeService.MAX_TRACKED_POLICIES);
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(busy));
        assertThatThrownBy(() -> service.exchange("DEMO", "real", 900)).isInstanceOfSatisfying(TrustException.class,
                e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED));
    }
}
