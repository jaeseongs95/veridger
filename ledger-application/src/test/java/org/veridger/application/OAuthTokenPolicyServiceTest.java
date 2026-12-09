// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.EffectiveTokenPolicy;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.database.repository.OAuthTokenPolicyRepository;
import org.veridger.database.repository.OAuthTokenPolicyRepository.PolicyRow;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;

class OAuthTokenPolicyServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");
    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");

    private OAuthTokenPolicyRepository repository;
    private OwnerAuditWriter audit;
    private OAuthTokenPolicyService service;

    @BeforeEach
    void setUp() {
        repository = mock(OAuthTokenPolicyRepository.class);
        audit = mock(OwnerAuditWriter.class);
        service = new OAuthTokenPolicyService(repository, audit, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    @DisplayName("resolveEffective falls back to local.yaml defaults when database override is null")
    void resolveEffectiveFallsBackToConfigDefaults() {
        when(repository.readPolicy()).thenReturn(new PolicyRow(null, null, null, null));

        EffectiveTokenPolicy effective = service.resolveEffective(Duration.ofMinutes(20), Duration.ofDays(14));

        assertThat(effective.overridden()).isFalse();
        assertThat(effective.accessTokenTtl()).isEqualTo(Duration.ofMinutes(20));
        assertThat(effective.refreshTokenTtl()).isEqualTo(Duration.ofDays(14));
    }

    @Test
    @DisplayName("resolveEffective prefers database override over local.yaml defaults")
    void resolveEffectivePrefersDatabaseOverride() {
        when(repository.readPolicy()).thenReturn(new PolicyRow(3600, 86400 * 7, OWNER.value(), NOW));

        EffectiveTokenPolicy effective = service.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30));

        assertThat(effective.overridden()).isTrue();
        assertThat(effective.accessTokenTtl()).isEqualTo(Duration.ofHours(1));
        assertThat(effective.refreshTokenTtl()).isEqualTo(Duration.ofDays(7));
    }

    @Test
    @DisplayName("updatePolicy persists validated durations and records OAUTH_TTL_SET audit with old and new values")
    void updatePolicyPersistsAndAudits() {
        when(repository.readPolicy()).thenReturn(new PolicyRow(null, null, null, null));

        StoredTokenPolicy saved = service.updatePolicy("6h", "60d", OWNER);

        assertThat(saved.overridden()).isTrue();
        assertThat(saved.accessTokenTtl()).isEqualTo(Duration.ofHours(6));
        assertThat(saved.refreshTokenTtl()).isEqualTo(Duration.ofDays(60));
        assertThat(saved.updatedBy()).isEqualTo(OWNER.value());
        assertThat(saved.updatedAt()).isEqualTo(NOW);

        verify(audit).record(eq(OWNER), eq(OwnerAction.OAUTH_TTL_SET), eq("oauth-token-policy"),
                eq("old=config-default new=6h/60d"));
        verify(repository).updatePolicy(21600, 5_184_000, OWNER.value(), NOW);
    }

    @Test
    @DisplayName("resetPolicy clears database override and records OAUTH_TTL_SET audit")
    void resetPolicyClearsOverrideAndAudits() {
        when(repository.readPolicy()).thenReturn(new PolicyRow(3600, 86400 * 7, OWNER.value(), NOW));

        StoredTokenPolicy cleared = service.resetPolicy(OWNER);

        assertThat(cleared.overridden()).isFalse();
        verify(audit).record(eq(OWNER), eq(OwnerAction.OAUTH_TTL_SET), eq("oauth-token-policy"),
                eq("old=1h/7d new=config-default"));
        verify(repository).updatePolicy(null, null, OWNER.value(), NOW);
    }

    @Test
    @DisplayName("updatePolicy rejects invalid duration syntax, out-of-range values, and refresh <= access")
    void updatePolicyRejectsInvalidInputs() {
        assertThatThrownBy(() -> service.updatePolicy("", "30d", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));

        assertThatThrownBy(() -> service.updatePolicy("0m", "30d", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_BE_POSITIVE));

        assertThatThrownBy(() -> service.updatePolicy("15w", "30d", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_BE_DURATION));

        assertThatThrownBy(() -> service.updatePolicy("30s", "30d", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.OUT_OF_RANGE));

        assertThatThrownBy(() -> service.updatePolicy("25h", "30d", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.OUT_OF_RANGE));

        assertThatThrownBy(() -> service.updatePolicy("15m", "4m", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.OUT_OF_RANGE));

        assertThatThrownBy(() -> service.updatePolicy("15m", "366d", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.OUT_OF_RANGE));

        assertThatThrownBy(() -> service.updatePolicy("6h", "6h", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_EXCEED));

        verifyNoInteractions(audit);
    }
}
