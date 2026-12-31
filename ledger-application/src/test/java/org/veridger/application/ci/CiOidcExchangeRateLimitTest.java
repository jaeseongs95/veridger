// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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
import org.veridger.testing.Waits;

/** The rate limit of the OIDC exchange counts only tokens that a trust policy verified (per policy, no limit per address). */
@VeridgerKind("UNIT")
class CiOidcExchangeRateLimitTest {

    private static final Instant NOW = Instant.parse("2026-12-10T12:00:00Z");
    private static final String ISSUER = "https://idp.example";

    private final OidcTrustService trustService = mock(OidcTrustService.class);
    private final OidcTrustRepository trusts = mock(OidcTrustRepository.class);
    private final OidcJwtVerifier verifier = mock(OidcJwtVerifier.class);
    private final OidcJtiRepository jtis = mock(OidcJtiRepository.class);
    private final CiExchangeTokenRepository exchanges = mock(CiExchangeTokenRepository.class);
    /** A context of its own for each test: the rate limiter counts what was exchanged. */
    private final AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    private CiOidcExchangeService service;

    @BeforeEach
    void assemble() {
        context.registerBean(OidcTrustService.class, () -> trustService);
        context.registerBean(OidcTrustRepository.class, () -> trusts);
        context.registerBean(OidcJwtVerifier.class, () -> verifier);
        context.registerBean(OidcJtiRepository.class, () -> jtis);
        context.registerBean(CiExchangeTokenRepository.class, () -> exchanges);
        context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
        context.registerBean("ledgerSecureRandom", SecureRandom.class, () -> new SecureRandom());
        context.register(ExchangeRateLimitConfiguration.class, CiOidcExchangeSteps.class, CiOidcExchangeService.class);
        context.refresh();
        service = context.getBean(CiOidcExchangeService.class);
    }

    @AfterEach
    void close() {
        context.close();
    }

    private static OidcTrustPolicy policy(String id) {
        return new OidcTrustPolicy(id, "DEMO", "P", ISSUER, "aud", "repo:acme/*", List.of(), 0, 0, null, null,
                OidcTrustState.ACTIVE, 0L, "passkey:owner", NOW, "passkey:owner", NOW);
    }

    private static ParsedJwt token(String signature) {
        return new ParsedJwt(OidcJwsAlgorithm.RS256, "k1", "a.b", signature, Map.of("iss", ISSUER));
    }

    private void live(OidcTrustPolicy policy) {
        stored(policy, OidcTrustState.ACTIVE);
        when(jtis.consume(eq(policy.id()), any(), any(), any())).thenReturn(true);
    }

    /** A clock whose first reading does not end until it is released. */
    private static final class HeldClock extends Clock {
        private final CountDownLatch reading = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicBoolean first = new AtomicBoolean(true);

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            if (first.compareAndSet(true, false)) {
                reading.countDown();
                try {
                    assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            }
            return NOW;
        }
    }

    private static PolicyRow row(String policyId, OidcTrustState state) {
        return new PolicyRow(policyId, "DEMO", "P", ISSUER, "aud", "repo:acme/*", JsonDocument.of("[]"), 0, 0, null, null, state,
                0L, "passkey:owner", NOW, "passkey:owner", NOW);
    }

    private void stored(OidcTrustPolicy policy, OidcTrustState state) {
        when(trusts.holdActive(policy.id())).thenReturn(state == OidcTrustState.ACTIVE);
        when(trusts.findById(policy.id())).thenReturn(Optional.of(row(policy.id(), state)));
    }

    /** The token {@code raw}, with the jti hash {@code raw}, is verified by every policy of {@code policies}. */
    private void verifiedBy(String raw, OidcTrustPolicy... policies) {
        ParsedJwt parsed = token(raw);
        when(verifier.parseStructure(raw)).thenReturn(Optional.of(parsed));
        for (OidcTrustPolicy policy : policies) {
            when(verifier.verifyAgainst(parsed, policy))
                    .thenReturn(Optional.of(new VerifiedToken("repo:acme/a", null, null, raw, NOW.plusSeconds(600))));
        }
    }

    private void assertRefused(String raw, TrustCode code) {
        assertThatThrownBy(() -> service.exchange("DEMO", raw, 900)).isInstanceOfSatisfying(TrustException.class,
                e -> assertThat(e.code()).isEqualTo(code));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7623")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7624")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7625")
    @Test
    @DisplayName("the windows of at most MAX_TRACKED_POLICIES policies are kept: another policy waits for the next minute, and no live "
            + "window is reset")
    void manyPoliciesDoNotResetALiveWindow() {
        OidcTrustPolicy busy = policy("tp_busy");
        AtomicReference<OidcTrustPolicy> current = new AtomicReference<>(busy);
        // one answer for all the policies of the test: every policy is live, and the current one is the policy of the issuer
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenAnswer(_ -> List.of(current.get()));
        when(trusts.holdActive(any())).thenReturn(true);
        when(trusts.findById(any())).thenAnswer(call -> Optional.of(row(call.getArgument(0), OidcTrustState.ACTIVE)));
        when(jtis.consume(any(), any(), any(), any())).thenReturn(true);
        ParsedJwt real = token("real");
        when(verifier.parseStructure("real")).thenReturn(Optional.of(real));
        VerifiedToken verified = new VerifiedToken("repo:acme/a", null, null, "jti", NOW.plusSeconds(600));
        when(verifier.verifyAgainst(eq(real), any())).thenReturn(Optional.of(verified));
        for (int i = 0; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE; i++) {
            service.exchange("DEMO", "real", 900);
        }
        for (int i = 1; i < CiOidcExchangeService.MAX_TRACKED_POLICIES; i++) {
            current.set(policy("tp_o" + i));
            service.exchange("DEMO", "real", 900);
        }
        assertThat(service.trackedPolicies()).isEqualTo(CiOidcExchangeService.MAX_TRACKED_POLICIES);
        current.set(policy("tp_late"));
        assertThatThrownBy(() -> service.exchange("DEMO", "real", 900)).isInstanceOfSatisfying(TrustException.class,
                e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED));
        assertThat(service.trackedPolicies()).isEqualTo(CiOidcExchangeService.MAX_TRACKED_POLICIES);
        current.set(busy);
        assertThatThrownBy(() -> service.exchange("DEMO", "real", 900)).isInstanceOfSatisfying(TrustException.class,
                e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7627")
    @Test
    @DisplayName("an exchange that the database fails gives its place back: the whole limit is there once the database answers again")
    void failedExchangesDoNotUseUpTheLimit() {
        OidcTrustPolicy policy = policy("tp_a");
        live(policy);
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(policy));
        verifiedBy("real", policy);
        int failures = CiOidcExchangeService.RATE_LIMIT_PER_MINUTE * 2;
        int[] calls = {0};
        when(jtis.consume(eq(policy.id()), any(), any(), any())).thenAnswer(ignored -> {
            if (++calls[0] <= failures) {
                throw new IllegalStateException("the connection was closed");
            }
            return true;
        });

        for (int i = 0; i < failures; i++) {
            assertThatThrownBy(() -> service.exchange("DEMO", "real", 900)).isInstanceOf(IllegalStateException.class)
                    .hasMessage("the connection was closed");
        }
        assertThat(service.trackedPolicies()).isZero();
        for (int i = 0; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE; i++) {
            assertThat(service.exchange("DEMO", "real", 900).trustId()).isEqualTo("tp_a");
        }
        assertRefused("real", TrustCode.CI_OIDC_RATE_LIMITED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7628")
    @Test
    @DisplayName("copies of one token presented while it is being exchanged hold one place together: another token is still issued")
    void copiesOfOneTokenHoldOnePlace() throws Exception {
        OidcTrustPolicy policy = policy("tp_a");
        live(policy);
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(policy));
        verifiedBy("leaked", policy);
        verifiedBy("other", policy);
        CountDownLatch storing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(jtis.consume(eq(policy.id()), eq("leaked"), any(), any())).thenAnswer(ignored -> {
            storing.countDown();
            return release.await(30, TimeUnit.SECONDS);
        });

        try (var pool = Executors.newSingleThreadExecutor()) {
            Future<CiOidcExchangeService.ExchangeResult> first = pool.submit(() -> service.exchange("DEMO", "leaked", 900));
            try {
                assertThat(storing.await(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isTrue();
                for (int i = 0; i < CiOidcExchangeService.RATE_LIMIT_PER_MINUTE; i++) {
                    assertRefused("leaked", TrustCode.CI_OIDC_REJECTED);
                }
                assertThat(service.exchange("DEMO", "other", 900).trustId()).isEqualTo("tp_a");
            } finally {
                release.countDown();
            }
            assertThat(first.get().trustId()).isEqualTo("tp_a");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7629")
    @Test
    @DisplayName("the time of an entry is read in its turn: a call that waits behind another one does not use a time read before it")
    void theTimeIsReadInTurn() throws Exception {
        HeldClock held = new HeldClock();
        ExchangeRateLimiter limiter = new ExchangeRateLimiter(held, 2, 2);
        Thread one = Thread.ofPlatform().daemon().start(() -> limiter.enter("tp_a", "one"));
        try {
            assertThat(held.reading.await(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isTrue();
            Thread two = Thread.ofPlatform().daemon().start(() -> limiter.enter("tp_a", "two"));
            Waits.untilOrFail("the second call waits for the first", Waits.STUCK,
                    () -> two.getState() == Thread.State.BLOCKED);
            held.release.countDown();
            assertThat(two.join(Waits.STUCK)).isTrue();
        } finally {
            held.release.countDown();
        }
        assertThat(one.join(Waits.STUCK)).isTrue();
        assertThatThrownBy(() -> limiter.enter("tp_a", "three")).isInstanceOfSatisfying(TrustException.class,
                e -> assertThat(e.code()).isEqualTo(TrustCode.CI_OIDC_RATE_LIMITED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7630")
    @Test
    @DisplayName("a policy paused after the token was verified is passed over: the next policy that verified the token issues the exchange")
    void aPausedPolicyIsPassedOver() {
        OidcTrustPolicy paused = policy("tp_paused");
        OidcTrustPolicy active = policy("tp_active");
        stored(paused, OidcTrustState.PAUSED);
        live(active);
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(paused, active));
        verifiedBy("real", paused, active);

        assertThat(service.exchange("DEMO", "real", 900).trustId()).isEqualTo("tp_active");
        verify(jtis, never()).consume(eq("tp_paused"), any(), any(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7631")
    @Test
    @DisplayName("a token used under one policy is refused outright: another policy that verifies it does not exchange it again")
    void aUsedTokenIsNotExchangedByTheNextPolicy() {
        OidcTrustPolicy used = policy("tp_used");
        OidcTrustPolicy next = policy("tp_next");
        live(used);
        live(next);
        when(jtis.consume(eq("tp_used"), any(), any(), any())).thenReturn(false);
        when(trustService.listActiveByProjectAndIssuer("DEMO", ISSUER)).thenReturn(List.of(used, next));
        verifiedBy("real", used, next);

        assertRefused("real", TrustCode.CI_OIDC_REJECTED);
        verify(jtis, never()).consume(eq("tp_next"), any(), any(), any());
        verify(exchanges, never()).insert(any());
    }
}
