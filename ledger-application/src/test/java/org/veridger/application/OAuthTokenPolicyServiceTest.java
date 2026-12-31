// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.OwnerAuditWriter;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.EffectiveTokenPolicy;
import org.veridger.application.oauth.OAuthTokenPolicyService.StoredTokenPolicy;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.OAuthTokenPolicyRepository;
import org.veridger.database.repository.OAuthTokenPolicyRepository.PolicyRow;
import org.veridger.database.repository.OwnerAuditRepository;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OwnerAuditEntry;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.DurationText;
import org.veridger.domain.value.OAuthTokenLifetimes;
import org.veridger.domain.value.OwnerIdentity;

@VeridgerKind("UNIT")
class OAuthTokenPolicyServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-09T12:00:00Z");
    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");

    private OAuthTokenPolicyRepository repository;
    private OwnerAuditRepository auditRepository;
    private IdAllocator ids;
    private OAuthTokenPolicyService service;

    @BeforeEach
    void setUp() {
        repository = mock(OAuthTokenPolicyRepository.class);
        auditRepository = mock(OwnerAuditRepository.class);
        ids = mock(IdAllocator.class);
        when(ids.next(Counter.OWNER_AUDIT)).thenReturn(1L);
        Clock fixedClock = Clock.fixed(NOW, ZoneOffset.UTC);
        OwnerAuditWriter audit = TestBeans.assemble(OwnerAuditWriter.class, List.of(auditRepository, ids, fixedClock));
        service = TestBeans.assemble(OAuthTokenPolicyService.class, List.of(repository, fixedClock));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0912")
    @Test
    @DisplayName("resolveEffective falls back to local.yaml defaults when database override is null or partially unset")
    void resolveEffectiveFallsBackToConfigDefaults() {
        when(repository.readPolicy()).thenReturn(new PolicyRow(null, null, null, null));

        EffectiveTokenPolicy effective = service.resolveEffective(Duration.ofMinutes(20), Duration.ofDays(14));

        assertThat(effective.overridden()).isFalse();
        assertThat(effective.accessTokenTtl()).isEqualTo(Duration.ofMinutes(20));
        assertThat(effective.refreshTokenTtl()).isEqualTo(Duration.ofDays(14));

        when(repository.readPolicy()).thenReturn(new PolicyRow(3600, null, OWNER.value(), NOW));
        StoredTokenPolicy partialAccessOnly = service.currentStoredPolicy();
        assertThat(partialAccessOnly.overridden()).isFalse();
        assertThat(partialAccessOnly.accessTokenTtl()).isEqualTo(Duration.ofHours(1));
        assertThat(partialAccessOnly.refreshTokenTtl()).isNull();

        EffectiveTokenPolicy fallbackFromPartial = service.resolveEffective(Duration.ofMinutes(20), Duration.ofDays(14));
        assertThat(fallbackFromPartial.overridden()).isFalse();
        assertThat(fallbackFromPartial.accessTokenTtl()).isEqualTo(Duration.ofMinutes(20));
        assertThat(fallbackFromPartial.refreshTokenTtl()).isEqualTo(Duration.ofDays(14));

        // Resetting a partially unset row still records old=config-default in owner_audit
        service.resetPolicy(service.currentStoredPolicy().shown(), OWNER);
        verify(auditRepository).insert(new OwnerAuditEntry(1L, NOW, OWNER.value(), OwnerAction.OAUTH_TTL_SET,
                "oauth-token-policy", "old=config-default new=config-default"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6004")
    @Test
    @DisplayName("resolveEffective prefers database override over local.yaml defaults")
    void resolveEffectivePrefersDatabaseOverride() {
        when(repository.readPolicy()).thenReturn(new PolicyRow(3600, 86400 * 7, OWNER.value(), NOW));

        EffectiveTokenPolicy effective = service.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30));

        assertThat(effective.overridden()).isTrue();
        assertThat(effective.accessTokenTtl()).isEqualTo(Duration.ofHours(1));
        assertThat(effective.refreshTokenTtl()).isEqualTo(Duration.ofDays(7));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0910")
    @Test
    @DisplayName("updatePolicy persists validated durations and records OAUTH_TTL_SET audit with old and new values")
    void updatePolicyPersistsAndAudits() {
        when(repository.readPolicy()).thenReturn(new PolicyRow(null, null, null, null));

        StoredTokenPolicy saved = service.updatePolicy("6h", "60d", service.currentStoredPolicy().shown(), OWNER);

        assertThat(saved.overridden()).isTrue();
        assertThat(saved.accessTokenTtl()).isEqualTo(Duration.ofHours(6));
        assertThat(saved.refreshTokenTtl()).isEqualTo(Duration.ofDays(60));
        assertThat(saved.updatedBy()).isEqualTo(OWNER.value());
        assertThat(saved.updatedAt()).isEqualTo(NOW);

        // the policy is read under the lock of the audit counter, so two changes at once do not both start from the old one
        InOrder order = inOrder(ids, repository);
        order.verify(ids).next(Counter.OWNER_AUDIT);
        order.verify(repository).readPolicy();
        verify(auditRepository).insert(new OwnerAuditEntry(1L, NOW, OWNER.value(), OwnerAction.OAUTH_TTL_SET,
                "oauth-token-policy", "old=config-default new=6h/60d"));
        verify(repository).updatePolicy(new OAuthTokenLifetimes(Duration.ofSeconds(21600), Duration.ofSeconds(5_184_000)),
                OWNER.value(), NOW);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0913")
    @Test
    @DisplayName("resetPolicy clears database override and records OAUTH_TTL_SET audit")
    void resetPolicyClearsOverrideAndAudits() {
        when(repository.readPolicy()).thenReturn(new PolicyRow(3600, 86400 * 7, OWNER.value(), NOW));

        StoredTokenPolicy cleared = service.resetPolicy(service.currentStoredPolicy().shown(), OWNER);

        assertThat(cleared.overridden()).isFalse();
        // the policy is read under the lock of the audit counter, so two changes at once do not both start from the old one
        InOrder order = inOrder(ids, repository);
        order.verify(ids).next(Counter.OWNER_AUDIT);
        order.verify(repository).readPolicy();
        verify(auditRepository).insert(new OwnerAuditEntry(1L, NOW, OWNER.value(), OwnerAction.OAUTH_TTL_SET,
                "oauth-token-policy", "old=1h/7d new=config-default"));
        verify(repository).updatePolicy(null, OWNER.value(), NOW);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0914")
    @Test
    @DisplayName("updatePolicy rejects invalid duration syntax and overflow")
    void updatePolicyRejectsInvalidInputs() {
        assertThatThrownBy(() -> service.updatePolicy(null, "30d", "not compared", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));

        assertThatThrownBy(() -> service.updatePolicy("", "30d", "not compared", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.REQUIRED));

        assertThatThrownBy(() -> service.updatePolicy("0m", "30d", "not compared", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_BE_POSITIVE));

        assertThatThrownBy(() -> service.updatePolicy("15w", "30d", "not compared", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_BE_DURATION));

        // Exceeds Long.MAX_VALUE during Long.parseLong
        assertThatThrownBy(() -> service.updatePolicy("99999999999999999999s", "30d", "not compared", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_BE_DURATION));

        // Fits in long but overflows Math.multiplyExact when multiplied by 86_400
        assertThatThrownBy(() -> service.updatePolicy("9223372036854775807d", "30d", "not compared", OWNER))
                .isInstanceOf(ValidationException.class)
                .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                        .isEqualTo(ValidationReason.MUST_BE_DURATION));

        verifyNoInteractions(ids, auditRepository);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0911")
    @Test
    @DisplayName("formatDuration selects the largest exact unit and falls back to seconds for sub-minute or zero values")
    void formatDurationSelectsLargestExactUnit() {
        assertThat(DurationText.format(Duration.ofDays(2))).isEqualTo("2d");
        assertThat(DurationText.format(Duration.ofHours(6))).isEqualTo("6h");
        assertThat(DurationText.format(Duration.ofMinutes(15))).isEqualTo("15m");
        assertThat(DurationText.format(Duration.ofSeconds(90))).isEqualTo("90s");
        assertThat(DurationText.format(Duration.ZERO)).isEqualTo("0s");
    }
}
