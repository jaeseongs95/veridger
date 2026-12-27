// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OidcClaimMatch;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.AuthorId;

/** The trust policies of the CI identity tokens. */
@VeridgerKind("UNIT")
class OidcTrustPolicyTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2088")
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
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("allow_sync", ValidationReason.OUT_OF_RANGE, List.of("0", "1"))));
        assertThatThrownBy(() -> new OidcTrustPolicy("tp_bad", "DEMO", "Bad", "https://idp.example", "veridger:demo",
                "repo:acme/*", List.of(), -1, 0, null, null, OidcTrustState.ACTIVE, 0L, "owner", T0, "owner", T0))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("allow_sync", ValidationReason.OUT_OF_RANGE, List.of("0", "1"))));
        assertThatThrownBy(() -> new OidcTrustPolicy("tp_bad", "DEMO", "Bad", "https://idp.example", "veridger:demo",
                "repo:acme/*", List.of(), 0, 2, null, null, OidcTrustState.ACTIVE, 0L, "owner", T0, "owner", T0))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("allow_private_jwks", ValidationReason.OUT_OF_RANGE, List.of("0", "1"))));
        assertThatThrownBy(() -> new OidcTrustPolicy("tp_bad", "DEMO", "Bad", "https://idp.example", "veridger:demo",
                "repo:acme/*", List.of(), 0, -1, null, null, OidcTrustState.ACTIVE, 0L, "owner", T0, "owner", T0))
                .isInstanceOfSatisfying(ValidationException.class, e -> assertThat(e.issues()).containsExactly(
                        new ValidationIssue("allow_private_jwks", ValidationReason.OUT_OF_RANGE, List.of("0", "1"))));
    }
}
