// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.refusal;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdminSessionPruner;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.application.admin.AdminSessionService.RestoreResult;
import org.veridger.application.admin.AdminSessionService.RestoreStatus;
import org.veridger.application.admin.AdminSessionService.SessionPolicy;
import org.veridger.application.admin.AdminSessionService.SessionsOverview;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.admin.AdminSessionService.VerifyResult;
import org.veridger.application.admin.AdminSessionService.VerifyStatus;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.IssuedCode;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.application.support.Expect;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LegacyPasskeys;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.LockWaits;

@VeridgerKind("INT")
@LedgerServiceTest
class AdminSessionServiceTest {

    private static final SignInBinding PASSKEY = SignInBinding.ofPasskey();
    private static final SignInBinding OIDC = new SignInBinding(AdminSignInMethod.OIDC, "0f".repeat(32));
    private static final SignInBinding TOKEN = new SignInBinding(AdminSignInMethod.TOKEN, "1e".repeat(32));
    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String CHROME_WIN = "Chrome / Windows";
    private static final String CURL_OTHER = "Curl / Other";

    @AfterEach
    void resetPolicyAndSessions(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        service.revokeAll(OWNER);
        service.updatePolicy(AdminSessionService.DEFAULT_TTL_MINUTES, "minutes", OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7973")
    @Test
    @DisplayName("session policy defaults to 1440 minutes (1 day), accepts valid bounds, and rejects invalid ranges/units")
    void policyBoundsAndAudit(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        assertThat(service.currentPolicy().ttlMinutes()).isEqualTo(1440);

        service.updatePolicy(15, "minutes", OWNER);
        assertThat(service.currentPolicy().ttlMinutes()).isEqualTo(15);

        service.updatePolicy(24, "hours", OWNER);
        assertThat(service.currentPolicy().ttlMinutes()).isEqualTo(1440);

        service.updatePolicy(30, "days", OWNER);
        assertThat(service.currentPolicy().ttlMinutes()).isEqualTo(43200);

        assertThatThrownBy(() -> service.updatePolicy(14, "minutes", OWNER))
                .satisfies(refusal("ttlValue", ValidationReason.OUT_OF_RANGE, "15", "43200"));
        assertThatThrownBy(() -> service.updatePolicy(31, "days", OWNER))
                .satisfies(refusal("ttlValue", ValidationReason.OUT_OF_RANGE, "15", "43200"));
        assertThatThrownBy(() -> service.updatePolicy(0, "hours", OWNER))
                .satisfies(refusal("ttlValue", ValidationReason.OUT_OF_RANGE, "15", "43200"));
        assertThatThrownBy(() -> service.updatePolicy(1, "weeks", OWNER))
                .satisfies(refusal("ttlUnit", ValidationReason.UNKNOWN_VALUE, "weeks"));
        assertThat(service.currentPolicy().ttlMinutes()).isEqualTo(43200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7974")
    @Test
    @DisplayName("single-use token rotation permits 5s same-client grace and kills entire family + records audit on reuse beyond grace")
    void tokenRotationAndReuseDetectionKillSwitch(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        TestClock clock = scenario.bean(TestClock.class);

        IssuedSession issued = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        assertThat(issued.maxAgeSeconds()).isEqualTo(86_400L);
        assertThat(issued.rawToken()).hasSize(43);

        // Concurrent request with T1 rotates T1 -> T2
        clock.set(clock.instant().plus(Duration.ofSeconds(10)));
        RestoreResult first = service.restoreAndRotate(issued.rawToken(), CHROME_WIN, PASSKEY);
        assertThat(first.status()).isEqualTo(RestoreStatus.RESTORED);
        assertThat(first.newRawToken()).isNotBlank().isNotEqualTo(issued.rawToken());

        // Within 5s grace window from same client family -> RESTORED_GRACE (no kill, no new token)
        clock.set(clock.instant().plus(Duration.ofSeconds(3)));
        RestoreResult grace = service.restoreAndRotate(issued.rawToken(), CHROME_WIN, PASSKEY);
        assertThat(grace.status()).isEqualTo(RestoreStatus.RESTORED_GRACE);
        assertThat(grace.newRawToken()).isNull();

        // Replay of old T1 beyond 5s grace -> COMPROMISED and kills the entire family (T2 and active session both die)
        clock.set(clock.instant().plus(Duration.ofSeconds(4)));
        RestoreResult replay = service.restoreAndRotate(issued.rawToken(), CHROME_WIN, PASSKEY);
        assertThat(replay.status()).isEqualTo(RestoreStatus.COMPROMISED);

        RestoreResult victimCookie = service.restoreAndRotate(first.newRawToken(), CHROME_WIN, PASSKEY);
        assertThat(victimCookie.status()).isEqualTo(RestoreStatus.REJECTED);

        VerifyResult victimActive = service.verifyAndTouch(issued.familyId(), CHROME_WIN);
        assertThat(victimActive.status()).isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);

        long compromiseAudits = scenario.ctx().jdbc()
                .sql("SELECT COUNT(*) FROM owner_audit WHERE operation = 'SESSION_COMPROMISE' AND detail LIKE '%REUSE_DETECTED%'")
                .query(Long.class).single();
        assertThat(compromiseAudits).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7975")
    @Test
    @DisplayName("client fingerprint mismatch on restore or active session verify immediately revokes family and logs compromise")
    void clientFingerprintMismatchRevokesFamily(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);

        IssuedSession s1 = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        RestoreResult stolenCookie = service.restoreAndRotate(s1.rawToken(), CURL_OTHER, PASSKEY);
        assertThat(stolenCookie.status()).isEqualTo(RestoreStatus.COMPROMISED);
        assertThat(service.verifyAndTouch(s1.familyId(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);

        IssuedSession s2 = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        VerifyResult hijackedActive = service.verifyAndTouch(s2.familyId(), CURL_OTHER);
        assertThat(hijackedActive.status()).isEqualTo(VerifyStatus.COMPROMISED);
        assertThat(service.restoreAndRotate(s2.rawToken(), CHROME_WIN, PASSKEY).status()).isEqualTo(RestoreStatus.REJECTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7976")
    @Test
    @DisplayName("absolute expiration never slides on rotation, downward policy change expires older sessions immediately, and upward change never extends issued sessions")
    void absoluteExpirationAndRetroactiveDownwardPolicy(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        TestClock clock = scenario.bean(TestClock.class);

        service.updatePolicy(60, "minutes", OWNER);
        IssuedSession session = service.createSession(OWNER, "owner", OIDC, CHROME_WIN);

        // Rotate after 30 minutes -> expiry stays at t0 + 60m
        clock.set(clock.instant().plus(Duration.ofMinutes(30)));
        RestoreResult rotated = service.restoreAndRotate(session.rawToken(), CHROME_WIN, OIDC);
        assertThat(rotated.status()).isEqualTo(RestoreStatus.RESTORED);
        assertThat(rotated.maxAgeSeconds()).isEqualTo(1800L);

        // Raising policy to 7 days never extends the already-issued 60m session
        service.updatePolicy(7, "days", OWNER);
        assertThat(service.verifyAndTouch(session.familyId(), CHROME_WIN).effectiveExpiresAt())
                .isEqualTo(session.expiresAt());

        // Lowering policy to 20 minutes immediately expires a 30-minute-old session
        service.updatePolicy(20, "minutes", OWNER);
        assertThat(service.verifyAndTouch(session.familyId(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        assertThat(service.restoreAndRotate(rotated.newRawToken(), CHROME_WIN, OIDC).status())
                .isEqualTo(RestoreStatus.REJECTED);
        assertThat(service.overview(null).activeSessions()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7977")
    @Test
    @DisplayName("logout, targeted revoke, revoke-all, malformed token rejection, and passkey revoke/reset immediately revoke live sessions")
    void revocationPathsAndPasskeyCoupling(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        PasskeyService passkeys = scenario.bean(PasskeyService.class);
        TestClock clock = scenario.bean(TestClock.class);

        // Two live passkeys allow testing PasskeyService.revoke(...) directly
        passkeys.issueCode(OwnerIdentity.of("cli:owner"), true);
        String userId = "dXNlci1oYW5kbGU";
        String id1 = UUID.randomUUID().toString().replace("-", "");
        String id2 = UUID.randomUUID().toString().replace("-", "");
        LegacyPasskeys.insert(scenario, new NewPasskey(id1, userId, Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("pk-" + id1).getBytes(java.nio.charset.StandardCharsets.UTF_8)), 0, 1, 0, 0,
                "internal", Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(("att-" + id1).getBytes(java.nio.charset.StandardCharsets.UTF_8)), "k1"));
        LegacyPasskeys.insert(scenario, new NewPasskey(id2, userId, Base64.getUrlEncoder().withoutPadding()
                .encodeToString(("pk-" + id2).getBytes(java.nio.charset.StandardCharsets.UTF_8)), 0, 1, 0, 0,
                "internal", Base64.getUrlEncoder().withoutPadding()
                        .encodeToString(("att-" + id2).getBytes(java.nio.charset.StandardCharsets.UTF_8)), "k2"));

        // Create PASSKEY + TOKEN sessions and test targeted revoke + overview
        IssuedSession passkeySess = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        IssuedSession tokenSess = service.createSession(OwnerIdentity.of("token:owner"), "owner", TOKEN, CHROME_WIN);
        IssuedSession logoutSess = service.createSession(OwnerIdentity.of("token:owner"), "owner", TOKEN, CHROME_WIN);

        clock.set(clock.instant().plus(Duration.ofSeconds(65)));
        assertThat(service.verifyAndTouch(passkeySess.familyId(), CHROME_WIN).status()).isEqualTo(VerifyStatus.VALID);

        SessionsOverview view = service.overview(tokenSess.familyId());
        assertThat(view.activeSessions()).hasSize(3);
        assertThat(view.activeSessions()).filteredOn(AdminSessionService.ActiveSessionView::current)
                .extracting(AdminSessionService.ActiveSessionView::familyId).containsExactly(tokenSess.familyId());

        // Logout by token revokes logoutSess immediately
        service.revokeOnLogout(null, logoutSess.rawToken());
        assertThat(service.verifyAndTouch(logoutSess.familyId(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);

        // Revoking one passkey immediately revokes PASSKEY admin sessions; a caller on a TOKEN session keeps it
        assertThat(passkeys.revoke(id1, tokenSess.familyId(), OWNER)).isFalse();
        assertThat(service.verifyAndTouch(passkeySess.familyId(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        assertThat(service.verifyAndTouch(tokenSess.familyId(), CHROME_WIN).status()).isEqualTo(VerifyStatus.VALID);

        // Resetting passkeys via issueCode(removeExisting=true) revokes any new PASSKEY session
        IssuedSession passkeySess2 = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        IssuedCode resetCode = passkeys.issueCode(OwnerIdentity.of("cli:owner"), true);
        assertThat(resetCode.closedPasskeys()).isEqualTo(1);
        assertThat(service.verifyAndTouch(passkeySess2.familyId(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);

        // Targeted revokeFamily + revokeAll
        IssuedSession extraSess = service.createSession(OwnerIdentity.of("token:owner"), "owner", TOKEN, CHROME_WIN);
        service.revokeFamily(extraSess.familyId(), OWNER);
        assertThat(service.verifyAndTouch(extraSess.familyId(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        assertThatThrownBy(() -> service.revokeFamily(" ", OWNER))
                .satisfies(refusal("familyId", ValidationReason.REQUIRED));

        assertThat(service.revokeAll(OWNER)).isEqualTo(1);
        assertThat(service.verifyAndTouch(tokenSess.familyId(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        assertThat(service.restoreAndRotate("not-a-valid-token", CHROME_WIN, PASSKEY).status()).isEqualTo(RestoreStatus.REJECTED);
        assertThat(service.restoreAndRotate("A".repeat(43), CHROME_WIN, PASSKEY).status()).isEqualTo(RestoreStatus.REJECTED);
        assertThat(service.restoreAndRotate("!".repeat(43), CHROME_WIN, PASSKEY).status()).isEqualTo(RestoreStatus.REJECTED);
        assertThat(service.restoreAndRotate(null, CHROME_WIN, PASSKEY).status()).isEqualTo(RestoreStatus.REJECTED);
        assertThat(service.verifyAndTouch(null, CHROME_WIN).status()).isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        assertThat(service.verifyAndTouch(" ", CHROME_WIN).status()).isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        assertThat(service.verifyAndTouch(UUID.randomUUID().toString(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        service.revokeFamily(UUID.randomUUID().toString(), OWNER);

        IssuedSession fallbackClient = service.createSession(OWNER, "owner", OIDC, "   ");
        assertThat(service.verifyAndTouch(fallbackClient.familyId(), null).status()).isEqualTo(VerifyStatus.VALID);
        service.revokeOnLogout(fallbackClient.familyId(), null);
        assertThat(service.verifyAndTouch(fallbackClient.familyId(), null).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        service.revokeOnLogout(null, "invalid-token");

        // Concurrent restore race on the same single-use token: one caller rotates (RESTORED) and the second hits grace
        IssuedSession concurrent = service.createSession(OWNER, "owner", OIDC, CHROME_WIN);
        try (var executor = Executors.newFixedThreadPool(2)) {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Callable<RestoreResult> attempt = () -> {
                barrier.await();
                return service.restoreAndRotate(concurrent.rawToken(), CHROME_WIN, OIDC);
            };
            Future<RestoreResult> f1 = executor.submit(attempt);
            Future<RestoreResult> f2 = executor.submit(attempt);
            List<RestoreStatus> statuses = List.of(f1.get().status(), f2.get().status());
            assertThat(statuses).containsExactlyInAnyOrder(RestoreStatus.RESTORED, RestoreStatus.RESTORED_GRACE);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        } catch (java.util.concurrent.ExecutionException failed) {
            throw new AssertionError(failed);
        }
    }

    /** Runs {@code operation} while a revocation of the family is open, so that it waits for the revocation, and answers its result. */
    private static <T> T behindARevocation(Scenario scenario, String familyId, Callable<T> operation)
            throws InterruptedException, ExecutionException, TimeoutException {
        HeldTransaction<Boolean> revocation = HeldTransaction.start(scenario.ctx(),
                () -> scenario.bean(AdminSessionRepository.class).revokeFamily(familyId,
                        scenario.bean(TestClock.class).instant(), OWNER.value(), AdminSessionRevocationReason.REVOKED));
        T result = revocation.commitBefore(operation);
        assertThat(revocation.release()).as("the family was revoked").isTrue();
        return result;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7978")
    @Test
    @DisplayName("concurrent revocation serializes against restoreAndRotate, RESTORED_GRACE, and verifyAndTouch without committing new tokens")
    void concurrentRevocationBlocksRestoreGraceAndTouch(Scenario scenario)
            throws InterruptedException, ExecutionException, TimeoutException {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        AdminSessionRepository repo = scenario.bean(AdminSessionRepository.class);
        TestClock clock = scenario.bean(TestClock.class);

        // (a) restoreAndRotate blocked behind held revocation -> REJECTED with no rotation or new token committed
        IssuedSession s1 = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        clock.set(clock.instant().plus(Duration.ofSeconds(10)));
        assertThat(behindARevocation(scenario, s1.familyId(),
                () -> service.restoreAndRotate(s1.rawToken(), CHROME_WIN, PASSKEY)).status()).isEqualTo(RestoreStatus.REJECTED);
        assertThat(scenario.ctx().jdbc()
                .sql("SELECT COUNT(*) FROM admin_session_token WHERE family_id = :id")
                .param("id", s1.familyId()).query(Long.class).single()).isEqualTo(1L);
        assertThat(repo.findToken(Sha256.ofText(s1.rawToken()).hex()).orElseThrow().rotatedAt()).isNull();

        // (b) RESTORED_GRACE blocked behind held revocation -> REJECTED instead of issuing grace
        IssuedSession s2 = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        clock.set(clock.instant().plus(Duration.ofSeconds(10)));
        RestoreResult firstRotate = service.restoreAndRotate(s2.rawToken(), CHROME_WIN, PASSKEY);
        assertThat(firstRotate.status()).isEqualTo(RestoreStatus.RESTORED);
        clock.set(clock.instant().plus(Duration.ofSeconds(2)));
        assertThat(behindARevocation(scenario, s2.familyId(),
                () -> service.restoreAndRotate(s2.rawToken(), CHROME_WIN, PASSKEY)).status()).isEqualTo(RestoreStatus.REJECTED);

        // (c) verifyAndTouch past touch interval blocked behind held revocation -> EXPIRED_OR_REVOKED
        IssuedSession s3 = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        clock.set(clock.instant().plus(Duration.ofSeconds(65)));
        assertThat(behindARevocation(scenario, s3.familyId(), () -> service.verifyAndTouch(s3.familyId(), CHROME_WIN))
                .status()).isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);

        // (d) Concurrent restoreAndRotate vs revokeAll across multiple rounds never leaves a usable unrevoked session
        for (int i = 0; i < 6; i++) {
            IssuedSession raced = service.createSession(OWNER, "owner", OIDC, CHROME_WIN);
            clock.set(clock.instant().plus(Duration.ofSeconds(5)));
            List<Parallel.Outcome<Object>> outcomes = Parallel.all(List.of(
                    () -> service.restoreAndRotate(raced.rawToken(), CHROME_WIN, OIDC),
                    () -> service.revokeAll(OWNER)));
            assertThat(outcomes).allSatisfy(o -> assertThat(o.failure()).isNull());
            RestoreResult raceResult = (RestoreResult) Objects.requireNonNull(outcomes.getFirst().value());
            assertThat(service.verifyAndTouch(raced.familyId(), CHROME_WIN).status())
                    .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
            if (raceResult.status() == RestoreStatus.RESTORED) {
                assertThat(service.restoreAndRotate(raceResult.newRawToken(), CHROME_WIN, OIDC).status())
                        .isEqualTo(RestoreStatus.REJECTED);
            } else {
                assertThat(raceResult.status()).isEqualTo(RestoreStatus.REJECTED);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7979")
    @Test
    @DisplayName("hasEnded is false for a blank or unknown family and a live one, true for a revoked family and for one older than a lowered policy, and changes nothing (the live family still verifies, the old one is not revoked)")
    void hasEndedReadsRevocationAndPolicyExpiry(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        AdminSessionRepository repo = scenario.bean(AdminSessionRepository.class);
        TestClock clock = scenario.bean(TestClock.class);

        IssuedSession old = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        IssuedSession revoked = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        service.revokeFamily(revoked.familyId(), OWNER);
        clock.set(clock.instant().plus(Duration.ofMinutes(20)));
        IssuedSession fresh = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);

        assertThat(service.hasEnded(null)).isFalse();
        assertThat(service.hasEnded(" ")).isFalse();
        assertThat(service.hasEnded(UUID.randomUUID().toString())).isFalse();
        assertThat(service.hasEnded(old.familyId())).isFalse();
        assertThat(service.hasEnded(revoked.familyId())).isTrue();

        service.updatePolicy(15, "minutes", OWNER);
        assertThat(service.hasEnded(old.familyId())).isTrue();
        assertThat(service.hasEnded(fresh.familyId())).isFalse();
        assertThat(repo.findFamily(old.familyId()).orElseThrow().revokedAt()).isNull();
        assertThat(service.verifyAndTouch(fresh.familyId(), CHROME_WIN).status()).isEqualTo(VerifyStatus.VALID);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7980")
    @Test
    @DisplayName("a session family that a lower policy ended stays ended when the policy is raised again: hasEnded is true, verifyAndTouch is EXPIRED_OR_REVOKED, its cookie token is REJECTED and its stored expiry is its creation plus the lower limit; a family inside the lower limit keeps its own expiry and stays valid; a family that an earlier lower policy ended while only the policy row held it ends for good at the next change too")
    void aLowerPolicyEndsFamiliesForGood(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        AdminSessionRepository repo = scenario.bean(AdminSessionRepository.class);
        TestClock clock = scenario.bean(TestClock.class);

        IssuedSession old = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        clock.set(clock.instant().plus(Duration.ofMinutes(20)));
        IssuedSession fresh = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);

        service.updatePolicy(15, "minutes", OWNER);
        assertThat(service.hasEnded(old.familyId())).isTrue();
        assertThat(repo.findFamily(old.familyId()).orElseThrow().expiresAt())
                .isEqualTo(repo.findFamily(old.familyId()).orElseThrow().createdAt().plus(Duration.ofMinutes(15)));

        service.updatePolicy(1, "days", OWNER);
        assertThat(service.hasEnded(old.familyId())).as("raising the policy does not undo the end").isTrue();
        assertThat(service.verifyAndTouch(old.familyId(), CHROME_WIN).status())
                .isEqualTo(VerifyStatus.EXPIRED_OR_REVOKED);
        assertThat(service.restoreAndRotate(old.rawToken(), CHROME_WIN, PASSKEY).status()).isEqualTo(RestoreStatus.REJECTED);
        assertThat(service.verifyAndTouch(fresh.familyId(), CHROME_WIN).status()).isEqualTo(VerifyStatus.VALID);
        assertThat(repo.findFamily(fresh.familyId()).orElseThrow().expiresAt())
                .as("the raise does not lengthen a family either")
                .isEqualTo(repo.findFamily(fresh.familyId()).orElseThrow().createdAt().plus(Duration.ofMinutes(15)));

        // a lower policy that only the policy row holds (as an earlier version left it): the next change stores the end
        IssuedSession earlier = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        scenario.ctx().jdbc().sql("UPDATE admin_session_policy SET ttl_minutes = 15 WHERE id = 1").update();
        clock.set(clock.instant().plus(Duration.ofMinutes(20)));
        service.updatePolicy(30, "days", OWNER);
        assertThat(service.hasEnded(earlier.familyId())).isTrue();
        assertThat(service.restoreAndRotate(earlier.rawToken(), CHROME_WIN, PASSKEY).status())
                .isEqualTo(RestoreStatus.REJECTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7981")
    @Test
    @DisplayName("a change of the policy and the sessions follow one another: a raise that runs while a lowering is open waits for it and then reads the lowered limit, so a family created meanwhile under the earlier limit is ended by the raise itself and stays ended after the policy is raised again; a restore of a family that an open lowering ends waits for it and is REJECTED")
    void aPolicyChangeAndTheSessionsFollowOneAnother(Scenario scenario)
            throws InterruptedException, ExecutionException, TimeoutException {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        TestClock clock = scenario.bean(TestClock.class);

        Instant now = clock.instant();
        HeldTransaction<SessionPolicy> lowering = HeldTransaction.start(scenario.ctx(),
                () -> service.updatePolicy(15, "minutes", OWNER));
        int holder = lowering.awaitHeld();
        clock.set(now.minus(Duration.ofMinutes(20)));
        IssuedSession missed = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        clock.set(now);
        assertThat(missed.maxAgeSeconds()).as("created under the limit the lowering has not committed yet")
                .isEqualTo(Duration.ofDays(1).getSeconds());
        Future<SessionPolicy> raise = Parallel.start(() -> service.updatePolicy(1, "days", OWNER));
        LockWaits.awaitWaitingFor(scenario.ctx().jdbc(), holder);
        assertThat(lowering.release().ttlMinutes()).isEqualTo(15);
        assertThat(raise.get(30, TimeUnit.SECONDS).ttlMinutes()).isEqualTo(1440);
        assertThat(service.currentPolicy().ttlMinutes()).isEqualTo(1440);
        assertThat(scenario.bean(AdminSessionRepository.class).findFamily(missed.familyId()).orElseThrow().expiresAt())
                .as("the raise read the lowered limit and stored the end it gives")
                .isEqualTo(now.minus(Duration.ofMinutes(5)));
        assertThat(service.hasEnded(missed.familyId())).as("the raise stores the end of the lowering").isTrue();
        service.updatePolicy(1, "days", OWNER);
        assertThat(service.hasEnded(missed.familyId())).isTrue();
        assertThat(service.restoreAndRotate(missed.rawToken(), CHROME_WIN, PASSKEY).status()).isEqualTo(RestoreStatus.REJECTED);

        service.updatePolicy(1, "days", OWNER);
        IssuedSession old = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        clock.set(clock.instant().plus(Duration.ofMinutes(20)));
        HeldTransaction<SessionPolicy> ending = HeldTransaction.start(scenario.ctx(),
                () -> service.updatePolicy(15, "minutes", OWNER));
        int ender = ending.awaitHeld();
        Future<RestoreResult> restore = Parallel.start(() -> service.restoreAndRotate(old.rawToken(), CHROME_WIN, PASSKEY));
        LockWaits.awaitWaitingFor(scenario.ctx().jdbc(), ender);
        ending.release();
        assertThat(restore.get(30, TimeUnit.SECONDS).status()).isEqualTo(RestoreStatus.REJECTED);
        service.updatePolicy(1, "days", OWNER);
        assertThat(service.hasEnded(old.familyId())).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7982")
    @Test
    @DisplayName("ASB-KDF-04: the salt of the installation is made at random the first time it is asked for (128 bits as hex), kept in the policy row and answered the same from then on; a salt that is already stored is kept")
    void credentialSaltIsMadeOnceAndKept(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        AdminSessionRepository repository = scenario.bean(AdminSessionRepository.class);
        String before = repository.readCredentialSalt().orElse(null);
        try {
            scenario.ctx().tx(() -> scenario.ctx().jdbc()
                    .sql("UPDATE admin_session_policy SET credential_salt = NULL WHERE id = 1").update());
            String made = service.credentialSalt();
            assertThat(made).matches("[0-9a-f]{32}");
            assertThat(repository.readCredentialSalt()).contains(made);
            assertThat(service.credentialSalt()).isEqualTo(made);

            scenario.ctx().tx(() -> scenario.ctx().jdbc()
                    .sql("UPDATE admin_session_policy SET credential_salt = NULL WHERE id = 1").update());
            String another = service.credentialSalt();
            assertThat(another).as("a new installation gets another salt").matches("[0-9a-f]{32}").isNotEqualTo(made);
        } finally {
            scenario.ctx().tx(() -> scenario.ctx().jdbc()
                    .sql("UPDATE admin_session_policy SET credential_salt = :salt WHERE id = 1").param("salt", before)
                    .update());
        }
    }

    /**
     * A family bound to the credential {@code before} is refused and revoked once {@code current} is the configured one, and a
     * family of {@code current} restores; the result of that restore.
     */
    private static RestoreResult restoresUnderTheCurrentCredentialOnly(Scenario scenario, OwnerIdentity owner,
            SignInBinding before, SignInBinding current) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        IssuedSession earlier = service.createSession(owner, "owner", before, CHROME_WIN);
        IssuedSession later = service.createSession(owner, "owner", current, CHROME_WIN);
        assertThat(service.restoreAndRotate(earlier.rawToken(), CHROME_WIN, current).status())
                .isEqualTo(RestoreStatus.REJECTED);
        assertThat(scenario.bean(AdminSessionRepository.class).findFamily(earlier.familyId()).orElseThrow()
                .revocationReason()).isEqualTo(AdminSessionRevocationReason.SIGN_IN_CHANGED);
        RestoreResult restored = service.restoreAndRotate(later.rawToken(), CHROME_WIN, current);
        assertThat(restored.status()).isEqualTo(RestoreStatus.RESTORED);
        return restored;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7983")
    @Test
    @DisplayName("a family restores only under the sign-in it signed in with and the credential it was bound to: under a passkey sign-in a token and an OpenID Connect family are REJECTED and revoked as SIGN_IN_CHANGED while a passkey family restores; under a changed admin token or a changed OpenID Connect owner the earlier family is REJECTED and revoked while a family of the current credential restores; a token family without a binding (as written before bindings were stored) is REJECTED; a passkey sign-in stores no binding")
    void aFamilyRestoresOnlyUnderItsOwnSignInAndCredential(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        AdminSessionRepository repo = scenario.bean(AdminSessionRepository.class);
        OwnerIdentity tokenOwner = OwnerIdentity.of("token:owner");
        OwnerIdentity oidcOwner = OwnerIdentity.of("oidc:https://idp.example#subject");
        SignInBinding tokenA = new SignInBinding(AdminSignInMethod.TOKEN, "aa".repeat(32));
        SignInBinding tokenB = new SignInBinding(AdminSignInMethod.TOKEN, "bb".repeat(32));
        SignInBinding oidcA = new SignInBinding(AdminSignInMethod.OIDC, "cc".repeat(32));
        SignInBinding oidcB = new SignInBinding(AdminSignInMethod.OIDC, "dd".repeat(32));

        // (1) the configured sign-in is a passkey
        IssuedSession token = service.createSession(tokenOwner, "owner", tokenA, CHROME_WIN);
        IssuedSession oidc = service.createSession(oidcOwner, "owner", oidcA, CHROME_WIN);
        IssuedSession passkey = service.createSession(OWNER, "owner",
                new SignInBinding(AdminSignInMethod.PASSKEY, "ee".repeat(32)),
                CHROME_WIN);
        assertThat(repo.findFamily(passkey.familyId()).orElseThrow().credentialBinding()).isNull();
        assertThat(service.restoreAndRotate(token.rawToken(), CHROME_WIN, PASSKEY).status())
                .isEqualTo(RestoreStatus.REJECTED);
        assertThat(service.restoreAndRotate(oidc.rawToken(), CHROME_WIN, PASSKEY).status())
                .isEqualTo(RestoreStatus.REJECTED);
        assertThat(service.restoreAndRotate(passkey.rawToken(), CHROME_WIN, PASSKEY).status())
                .isEqualTo(RestoreStatus.RESTORED);
        assertThat(repo.findFamily(token.familyId()).orElseThrow().revocationReason())
                .isEqualTo(AdminSessionRevocationReason.SIGN_IN_CHANGED);
        assertThat(repo.findFamily(oidc.familyId()).orElseThrow().revocationReason())
                .isEqualTo(AdminSessionRevocationReason.SIGN_IN_CHANGED);
        assertThat(service.restoreAndRotate(token.rawToken(), CHROME_WIN, tokenA).status())
                .as("a revoked family stays refused under its own sign-in").isEqualTo(RestoreStatus.REJECTED);

        // (2) the admin token changed
        RestoreResult restoredToken = restoresUnderTheCurrentCredentialOnly(scenario, tokenOwner, tokenA, tokenB);
        assertThat(restoredToken.signInMethod()).isEqualTo(AdminSignInMethod.TOKEN);
        assertThat(service.restoreAndRotate(restoredToken.newRawToken(), CHROME_WIN, oidcB).status())
                .as("a token family under an OpenID Connect sign-in").isEqualTo(RestoreStatus.REJECTED);

        // (3) the OpenID Connect owner changed
        assertThat(restoresUnderTheCurrentCredentialOnly(scenario, oidcOwner, oidcA, oidcB).signInMethod())
                .isEqualTo(AdminSignInMethod.OIDC);

        // (4) a family without a binding, and a configured sign-in without a credential
        IssuedSession unbound = service.createSession(tokenOwner, "owner",
                new SignInBinding(AdminSignInMethod.TOKEN, null), CHROME_WIN);
        assertThat(repo.findFamily(unbound.familyId()).orElseThrow().credentialBinding()).isNull();
        assertThat(service.restoreAndRotate(unbound.rawToken(), CHROME_WIN, tokenB).status())
                .isEqualTo(RestoreStatus.REJECTED);
        IssuedSession bound = service.createSession(tokenOwner, "owner", tokenB, CHROME_WIN);
        assertThat(service.restoreAndRotate(bound.rawToken(), CHROME_WIN,
                new SignInBinding(AdminSignInMethod.TOKEN, null)).status())
                .isEqualTo(RestoreStatus.REJECTED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7984")
    @Test
    @DisplayName("pruneExpiredAndRevoked removes only sessions past retention grace while preserving active, unexpired, and recent reuse-detection sessions")
    void pruneRemovesOnlyStaleSessionsPastRetention(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        AdminSessionPruner pruner = scenario.bean(AdminSessionPruner.class);
        TestClock clock = scenario.bean(TestClock.class);

        // Old expired session (1d TTL -> expires at t+1d) and old compromised session (revoked at t0)
        IssuedSession staleExpired = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        IssuedSession staleCompromised = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        assertThat(service.restoreAndRotate(staleCompromised.rawToken(), CURL_OTHER, PASSKEY).status())
                .isEqualTo(RestoreStatus.COMPROMISED);

        // Long-lived unexpired session (30d TTL -> expires at t0 + 30d; rotated at t0 + 1h)
        service.updatePolicy(30, "days", OWNER);
        clock.set(clock.instant().plus(Duration.ofHours(1)));
        IssuedSession longLived = service.createSession(OWNER, "owner", OIDC, CHROME_WIN);
        clock.set(clock.instant().plus(Duration.ofHours(1)));
        RestoreResult longRotated = service.restoreAndRotate(longLived.rawToken(), CHROME_WIN, OIDC);
        assertThat(longRotated.status()).isEqualTo(RestoreStatus.RESTORED);

        // Advance to t0 + 29d: neither stale session has passed 30d post-expiry/revocation retention yet
        clock.set(clock.instant().plus(Duration.ofDays(29)));
        IssuedSession recentRevoked = service.createSession(OWNER, "owner", TOKEN, CHROME_WIN);
        service.revokeFamily(recentRevoked.familyId(), OWNER);
        assertThat(pruner.prune(AdminSessionService.DEFAULT_RETENTION).deletedFamilies()).isZero();

        // Advance another 3d (now >32d after staleCompromised revocation and >31d after staleExpired expiry)
        // Wait: keep longLived alive by creating a fresh active session at t+32d (longLived itself also expired at t+30d+1h,
        // within 30d retention!). Verify BOTH longLived (expired < 30d ago) and fresh active stay intact.
        clock.set(clock.instant().plus(Duration.ofDays(3)));
        IssuedSession freshActive = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);

        AdminSessionPruner.Run pruned = pruner.prune(AdminSessionService.DEFAULT_RETENTION);
        assertThat(pruned.deletedFamilies()).isGreaterThanOrEqualTo(2);
        assertThat(scenario.ctx().jdbc()
                .sql("SELECT COUNT(*) FROM admin_session_family WHERE family_id IN (:ids)")
                .param("ids", List.of(staleExpired.familyId(), staleCompromised.familyId()))
                .query(Long.class).single()).isZero();
        assertThat(scenario.ctx().jdbc()
                .sql("SELECT COUNT(*) FROM admin_session_token WHERE family_id IN (:ids)")
                .param("ids", List.of(staleExpired.familyId(), staleCompromised.familyId()))
                .query(Long.class).single()).isZero();

        // Preserved: longLived (expired within retention + its rotated tokens), recentRevoked, and freshActive
        assertThat(scenario.ctx().jdbc()
                .sql("SELECT COUNT(*) FROM admin_session_family WHERE family_id IN (:ids)")
                .param("ids", List.of(longLived.familyId(), recentRevoked.familyId(), freshActive.familyId()))
                .query(Long.class).single()).isEqualTo(3L);
        assertThat(service.verifyAndTouch(freshActive.familyId(), CHROME_WIN).status()).isEqualTo(VerifyStatus.VALID);

        // Verify multi-batch pruning loop with small batchSize=1 across 2 eligible sessions (1d TTL)
        service.updatePolicy(1, "days", OWNER);
        IssuedSession extraStale1 = service.createSession(OWNER, "owner", TOKEN, CHROME_WIN);
        IssuedSession extraStale2 = service.createSession(OWNER, "owner", TOKEN, CHROME_WIN);
        clock.set(clock.instant().plus(Duration.ofDays(32)));
        AdminSessionPruner.Run batched = pruner.prune(AdminSessionService.DEFAULT_RETENTION, 1, 10);
        assertThat(batched.deletedFamilies()).isGreaterThanOrEqualTo(2);
        assertThat(scenario.ctx().jdbc()
                .sql("SELECT COUNT(*) FROM admin_session_family WHERE family_id IN (:ids)")
                .param("ids", List.of(extraStale1.familyId(), extraStale2.familyId()))
                .query(Long.class).single()).isZero();
        service.updatePolicy(1440, "minutes", OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7985")
    @Test
    @DisplayName("FUP-14: a lifetime without a unit is refused as an unknown unit naming the three units, and a sign-out that carries a blank session id signs out the family of its persistent token")
    void fup14_aMissingUnitIsRefusedAndABlankSessionIdFallsBackToTheToken(Scenario scenario) {
        AdminSessionService service = scenario.bean(AdminSessionService.class);
        LedgerException refused = Expect.failure(() -> service.updatePolicy(1, null, OWNER),
                ValidationCode.VALIDATION_FAILED);
        assertThat(refused.args()).containsExactly("ttlUnit");
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);

        IssuedSession session = service.createSession(OWNER, "owner", PASSKEY, CHROME_WIN);
        service.revokeOnLogout("   ", session.rawToken());
        assertThat(scenario.bean(AdminSessionRepository.class).findFamily(session.familyId()).orElseThrow()
                .revocationReason()).isEqualTo(AdminSessionRevocationReason.LOGOUT);
    }
}
