// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAccessTokenCodec;
import org.veridger.application.oauth.OAuthKeyAdminService;
import org.veridger.application.oauth.OAuthKeyAdminService.RetireOutcome;
import org.veridger.application.oauth.OAuthKeyAdminService.Retired;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.LoadedKey;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthSigningKeyRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.rule.OAuthKeyState;
import org.veridger.domain.value.AuthorId;
import org.veridger.testing.database.LockWaits;

/**
 * OAP-09: the owner retires a signing key that no longer signs. The retired key verifies the access tokens it issued
 * before its retirement for one access-token lifetime more, then leaves the verification and the JWKS; a token it
 * signed after its retirement is never accepted. The startup leaves retired keys out (a new key is made when only
 * retired ones are on disk) and never brings them back. The active key and an unknown key are refused.
 *
 * <p>OAP-20: a retirement writes one owner audit row ({@code OAUTH_KEY_RETIRED}); a refused retirement and a call for a
 * key retired before write none.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthKeyRetireTest {

    private static final Duration LIFETIME = OAuthFlows.POLICY.accessTokenTtl();
    private static final String REDIRECT = "https://client.example.test/cb";

    private static String mint(Scenario s, Instant issuedAt, Instant expiresAt) {
        return s.bean(OAuthAccessTokenCodec.class).mint(OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI,
                AuthorId.of("oauth:retire-test"), "oc_retire", UUID.randomUUID().toString(), "mcp:tools", issuedAt,
                expiresAt);
    }

    private static boolean verifies(Scenario s, String token) {
        return s.bean(OAuthAccessTokenCodec.class).verifyJwt(token, OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI,
                s.bean(TestClock.class).instant(), LIFETIME).isPresent();
    }

    private static long retirements(Scenario s, String... keyIds) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_KEY_RETIRED' AND subject IN (:keys)")
                .param("keys", List.of(keyIds)).query(Long.class).single();
    }

    private static List<String> published(Scenario s) {
        return s.bean(OAuthKeyBootstrapService.class).listVerifyingKeys(LIFETIME).stream()
                .map(OAuthSigningKey::keyId).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8435")
    @Test
    @DisplayName("OAP-09: a retired key verifies its earlier tokens for one access-token lifetime, then leaves the verification and the JWKS; a token it signed after its retirement is refused")
    void retiredKeyVerifiesItsTokensForOneLifetime(Scenario s, @TempDir Path first, @TempDir Path second) {
        TestClock clock = s.bean(TestClock.class);
        Instant start = clock.instant();
        OAuthSigningKey old = OAuthFlows.installKey(s, first);
        TokenOutcome.Issued session = OAuthFlows.issued(s, REDIRECT, null);
        String longLived = mint(s, start, start.plus(Duration.ofHours(2)));
        String signedLater = mint(s, start.plus(Duration.ofMinutes(2)), start.plus(Duration.ofHours(2)));
        OAuthSigningKey current = OAuthFlows.installKey(s, second);
        assertThat(s.bean(OAuthSigningKeyRepository.class).findByKeyId(old.keyId()).orElseThrow().state())
                .isEqualTo(OAuthKeyState.VERIFY_ONLY);

        clock.set(start.plus(Duration.ofMinutes(1)));
        Retired retired = s.bean(OAuthKeyAdminService.class).retire(old.keyId(), OAuthFlows.OWNER);
        assertThat(retired).isEqualTo(new Retired(old.keyId(), RetireOutcome.RETIRED, clock.instant()));
        assertThat(s.bean(OAuthKeyAdminService.class).retire(" " + old.keyId() + " ", OAuthFlows.OWNER))
                .isEqualTo(new Retired(old.keyId(), RetireOutcome.ALREADY_RETIRED, clock.instant()));

        clock.set(start.plus(Duration.ofMinutes(5)));
        OAuthTokenService tokens = s.bean(OAuthTokenService.class);
        assertThat(tokens.authenticateAccessToken(session.accessToken(), OAuthFlows.POLICY))
                .as("a token of the retired key within its lifetime").isPresent();
        assertThat(tokens.authenticateAccessToken(session.accessToken(), OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI))
                .as("without the lifetime of the policy a retired key verifies nothing").isEmpty();
        assertThat(verifies(s, longLived)).isTrue();
        assertThat(verifies(s, signedLater)).as("signed after the retirement").isFalse();
        assertThat(published(s)).contains(old.keyId(), current.keyId());

        TokenOutcome.Issued refreshed = (TokenOutcome.Issued) OAuthFlows.refresh(s,
                tokens.authenticateAccessToken(session.accessToken(), OAuthFlows.POLICY).orElseThrow().clientId(),
                Objects.requireNonNull(session.refreshToken()), null);
        assertThat(tokens.authenticateAccessToken(refreshed.accessToken(), OAuthFlows.POLICY))
                .as("the session goes on with a token of the current key").isPresent();

        clock.set(start.plus(Duration.ofMinutes(1)).plus(LIFETIME));
        assertThat(verifies(s, longLived)).as("one lifetime after the retirement").isFalse();
        assertThat(published(s)).doesNotContain(old.keyId()).contains(current.keyId());
        assertThat(s.bean(OAuthKeyStore.class).toJwks(s.bean(OAuthKeyBootstrapService.class)
                .listVerifyingKeys(LIFETIME))).extracting(OAuthKeyStore.JwkKey::kid).doesNotContain(old.keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8436")
    @Test
    @DisplayName("OAP-09: the startup leaves a retired key file out, makes a new key when only retired ones are on disk, and keeps the retired row")
    void startupLeavesRetiredKeysOut(Scenario s, @TempDir Path keys) {
        OAuthKeyStore keyStore = s.bean(OAuthKeyStore.class);
        OAuthKeyBootstrapService bootstrap = s.bean(OAuthKeyBootstrapService.class);
        OAuthSigningKey old = OAuthFlows.installKey(s, keys);
        s.ctx().jdbc().sql("UPDATE oauth_signing_key SET key_state = 'VERIFY_ONLY' WHERE key_id = :kid")
                .param("kid", old.keyId()).update();
        s.bean(OAuthKeyAdminService.class).retire(old.keyId(), OAuthFlows.OWNER);

        assertThat(bootstrap.retiredKeyIds()).contains(old.keyId());
        List<LoadedKey> loaded = keyStore.prepareOnDisk(keys, bootstrap.retiredKeyIds());
        assertThat(loaded).extracting(LoadedKey::keyId).doesNotContain(old.keyId()).hasSize(1);
        OAuthSigningKey fresh = bootstrap.reconcileDatabase(loaded);
        keyStore.selectActiveKey(fresh.keyId());

        assertThat(fresh.keyId()).isNotEqualTo(old.keyId());
        assertThat(fresh.state()).isEqualTo(OAuthKeyState.ACTIVE);
        assertThat(keyStore.requireActiveSigningMaterial().keyId()).isEqualTo(fresh.keyId());
        assertThat(s.bean(OAuthSigningKeyRepository.class).findByKeyId(old.keyId()).orElseThrow().state())
                .isEqualTo(OAuthKeyState.RETIRED);
        assertThat(Files.exists(keys.resolve(old.keyId() + ".ed25519"))).as("the retired file stays").isTrue();

        List<LoadedKey> again = keyStore.prepareOnDisk(keys, bootstrap.retiredKeyIds());
        assertThat(again).extracting(LoadedKey::keyId).containsExactly(fresh.keyId());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8437")
    @Test
    @DisplayName("OAP-09: the active key, an unknown key, a blank and a too long id are refused and change nothing")
    void refusals(Scenario s, @TempDir Path keys) {
        OAuthKeyAdminService admin = s.bean(OAuthKeyAdminService.class);
        OAuthSigningKey active = OAuthFlows.installKey(s, keys);

        LedgerException activeRefused = Expect.failure(() -> admin.retire(active.keyId(), OAuthFlows.OWNER),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(activeRefused).reason()).isEqualTo(ValidationReason.OAUTH_KEY_ACTIVE);
        assertThat(s.bean(OAuthSigningKeyRepository.class).findByKeyId(active.keyId()).orElseThrow().state())
                .isEqualTo(OAuthKeyState.ACTIVE);

        Expect.fails(() -> admin.retire("f".repeat(32), OAuthFlows.OWNER), LookupCode.NOT_FOUND);
        assertThat(Expect.firstIssue(Expect.failure(() -> admin.retire("  ", OAuthFlows.OWNER), ValidationCode.VALIDATION_FAILED))
                .reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(Expect.firstIssue(Expect.failure(() -> admin.retire(null, OAuthFlows.OWNER), ValidationCode.VALIDATION_FAILED))
                .reason()).isEqualTo(ValidationReason.REQUIRED);
        assertThat(Expect.firstIssue(Expect.failure(() -> admin.retire("f".repeat(33), OAuthFlows.OWNER),
                ValidationCode.VALIDATION_FAILED)).reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8438")
    @Test
    @DisplayName("OAP-09: a key whose state another transaction changes while the retirement waits for its row is refused as CONCURRENT_MODIFICATION")
    void concurrentStateChangeIsRefused(Scenario s, @TempDir Path first, @TempDir Path second) throws Exception {
        OAuthSigningKey old = OAuthFlows.installKey(s, first);
        OAuthFlows.installKey(s, second);
        HeldTransaction<Integer> promoted = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("UPDATE oauth_signing_key SET key_state = 'ACTIVE' WHERE key_id = :kid")
                .param("kid", old.keyId()).update());
        int holder = promoted.awaitHeld();
        Future<Retired> retiring = Parallel.start(() -> s.bean(OAuthKeyAdminService.class).retire(old.keyId(), OAuthFlows.OWNER));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        promoted.release();

        Throwable failure = org.assertj.core.api.Assertions.catchThrowable(retiring::get);
        assertThat(failure.getCause()).isInstanceOfSatisfying(LedgerException.class,
                refused -> assertThat(refused.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
        assertThat(s.bean(OAuthSigningKeyRepository.class).findByKeyId(old.keyId()).orElseThrow().state())
                .isEqualTo(OAuthKeyState.ACTIVE);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM owner_audit WHERE subject = :kid")
                .param("kid", old.keyId()).query(Long.class).single()).as("the refused retirement is not audited")
                .isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9884")
    @Test
    @DisplayName("a key that is retired after the clock was set back is retired at the time it was made, and the answer and the audit row name that time")
    void aRetirementAfterTheClockWentBack(Scenario s, @TempDir Path first, @TempDir Path second) {
        TestClock clock = s.bean(TestClock.class);
        OAuthSigningKey old = OAuthFlows.installKey(s, first);
        OAuthFlows.installKey(s, second);
        clock.set(old.createdAt().minusSeconds(1));

        Retired retired = s.bean(OAuthKeyAdminService.class).retire(old.keyId(), OAuthFlows.OWNER);

        assertThat(retired).isEqualTo(new Retired(old.keyId(), RetireOutcome.RETIRED, old.createdAt()));
        assertThat(s.bean(OAuthSigningKeyRepository.class).findByKeyId(old.keyId()).orElseThrow().retiredAt())
                .isEqualTo(old.createdAt());
        assertThat(s.ctx().jdbc().sql("SELECT detail FROM owner_audit WHERE subject = :kid AND operation = 'OAUTH_KEY_RETIRED'")
                .param("kid", old.keyId()).query(String.class).single()).isEqualTo("retired_at=" + old.createdAt());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8439")
    @Test
    @DisplayName("OAP-20: a retirement writes one owner audit row; the active key, an unknown key and a key retired before write none")
    void retirementIsAuditedOnce(Scenario s, @TempDir Path first, @TempDir Path second) {
        TestClock clock = s.bean(TestClock.class);
        OAuthKeyAdminService admin = s.bean(OAuthKeyAdminService.class);
        OAuthSigningKey old = OAuthFlows.installKey(s, first);
        OAuthSigningKey current = OAuthFlows.installKey(s, second);
        String unknown = "f".repeat(32);

        Retired retired = admin.retire(old.keyId(), OAuthFlows.OWNER);
        assertThat(retirements(s, old.keyId())).isEqualTo(1);
        assertThat(s.ctx().jdbc().sql("SELECT actor, operation, detail FROM owner_audit WHERE subject = :kid")
                .param("kid", old.keyId()).query().listOfRows()).singleElement().satisfies(row -> {
                    assertThat(row.get("actor")).isEqualTo(OAuthFlows.OWNER.value());
                    assertThat(row.get("operation")).isEqualTo("OAUTH_KEY_RETIRED");
                    assertThat(row.get("detail")).isEqualTo("retired_at=" + clock.instant());
                });
        assertThat(retired.outcome()).isEqualTo(RetireOutcome.RETIRED);

        assertThat(admin.retire(old.keyId(), OAuthFlows.OWNER).outcome()).isEqualTo(RetireOutcome.ALREADY_RETIRED);
        Expect.refused(() -> admin.retire(current.keyId(), OAuthFlows.OWNER), "key_id", ValidationReason.OAUTH_KEY_ACTIVE);
        Expect.fails(() -> admin.retire(unknown, OAuthFlows.OWNER), LookupCode.NOT_FOUND);
        Expect.refused(() -> admin.retire(" ", OAuthFlows.OWNER), "key_id", ValidationReason.REQUIRED);
        assertThat(retirements(s, old.keyId(), current.keyId(), unknown, " ", ""))
                .as("a refusal and a key retired before are not audited").isEqualTo(1);
    }
}
