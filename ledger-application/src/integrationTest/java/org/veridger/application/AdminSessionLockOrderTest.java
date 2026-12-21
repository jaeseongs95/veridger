// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LegacyPasskeys;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.database.LockWaits;

/**
 * ASB-LOCK-01 .. ASB-LOCK-04: the order of the locks of the owner's operations on the admin sessions. Every one of them takes
 * the row of the counter {@code OWNER_AUDIT} first (its audit row), then the policy row and the session family rows, as the
 * owner's operations on the passkeys do, so two of them never hold rows the other one waits for. The meetings are made
 * deterministic by the lock of the database (a second connection holds the counter or a row, the operation under test is
 * waited for in {@code pg_stat_activity}, the rows it holds are read from a third connection with SKIP LOCKED), not by the
 * clock. No test retries a deadlock.
 */
@LedgerServiceTest
class AdminSessionLockOrderTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final OwnerIdentity CLI = OwnerIdentity.of("cli:owner");
    private static final SignInBinding PASSKEY = SignInBinding.ofPasskey();
    private static final SignInBinding TOKEN = new SignInBinding(AdminSignInMethod.TOKEN, "1e".repeat(32));
    private static final String CLIENT = "Chrome / Windows";
    private static final String USER = "dXNlci1oYW5kbGU";

    @AfterEach
    void resetPolicyAndSessions(Scenario s) {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        sessions.revokeAll(OWNER);
        sessions.updatePolicy(AdminSessionService.DEFAULT_TTL_MINUTES, "minutes", OWNER);
    }

    private static NewPasskey passkey(String label) {
        String id = UUID.randomUUID().toString().replace("-", "");
        return new NewPasskey(id, USER, b64("cose-key-" + id), 0, 1, 0, 0, "internal", b64("attestation-" + id), label);
    }

    private static String b64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** The reset of the passkeys and then {@code count} live ones (as an installation from before the one-passkey rule). */
    private static List<String> livePasskeys(Scenario s, int count) {
        s.bean(PasskeyService.class).issueCode(CLI, true);
        List<NewPasskey> made = IntStream.range(0, count).mapToObj(i -> passkey("key" + i)).toList();
        made.forEach(key -> LegacyPasskeys.insert(s, key));
        return made.stream().map(NewPasskey::credentialId).toList();
    }

    /** Live families of {@code signIn} created 20 minutes ago (under the 1-day policy), so a 15-minute limit ends them. */
    private static List<String> familiesCreated20MinutesAgo(Scenario s, SignInBinding signIn, int count) {
        TestClock clock = s.bean(TestClock.class);
        Instant now = clock.instant();
        clock.set(now.minus(Duration.ofMinutes(20)));
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(s.bean(AdminSessionService.class).createSession(OWNER, "owner", signIn, CLIENT).familyId());
        }
        clock.set(now);
        return ids;
    }

    private static List<String> audit(Scenario s, String operation) {
        List<@Nullable String> rows = s.ctx().jdbc()
                .sql("SELECT COALESCE(detail, '') FROM owner_audit WHERE operation = :operation ORDER BY id")
                .param("operation", operation).query(String.class).list();
        List<String> out = new ArrayList<>(rows.size());
        for (String row : rows) {
            out.add(Objects.requireNonNull(row));
        }
        return out;
    }

    /**
     * Starts {@code operation} while a second connection holds the row of the counter {@code OWNER_AUDIT}, waits until the
     * operation waits for it, and returns what it holds at that moment: the given family rows and the policy row ({@code "policy"})
     * that a third connection cannot lock (SKIP LOCKED skips every locked row). The operation ends after the counter is let go.
     */
    private static List<String> heldWhileWaitingForTheAuditCounter(Scenario s, List<String> families, Runnable operation)
            throws Exception {
        HeldTransaction<Integer> counter = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("UPDATE id_counter SET issued_no = issued_no WHERE name = 'OWNER_AUDIT'").update());
        int holder = counter.awaitHeld();
        Future<Boolean> running = Parallel.start(() -> {
            operation.run();
            return Boolean.TRUE;
        });
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        List<String> held = s.ctx().tx(() -> {
            List<@Nullable String> free = s.ctx().jdbc()
                    .sql("SELECT family_id FROM admin_session_family WHERE family_id IN (:ids) FOR UPDATE SKIP LOCKED")
                    .param("ids", families).query(String.class).list();
            List<String> locked = new ArrayList<>(families.stream().filter(id -> !free.contains(id)).toList());
            if (s.ctx().jdbc().sql("SELECT id FROM admin_session_policy WHERE id = 1 FOR UPDATE SKIP LOCKED")
                    .query(Integer.class).list().isEmpty()) {
                locked.add("policy");
            }
            return locked;
        });
        counter.release();
        running.get(60, TimeUnit.SECONDS);
        return held;
    }

    @Test
    @DisplayName("ASB-LOCK-01: the audit counter is the first lock of every owner operation on the admin sessions: lowering the lifetime, revoking all, revoking one, closing a passkey and the passkey reset hold no session family row and not the policy row while they wait for it")
    void auditCounterFirst_ownerSessionOperationsHoldNoFamilyWhileWaitingForTheCounter(Scenario s) throws Exception {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        PasskeyService passkeys = s.bean(PasskeyService.class);

        List<String> lowered = familiesCreated20MinutesAgo(s, PASSKEY, 3);
        assertThat(heldWhileWaitingForTheAuditCounter(s, lowered, () -> sessions.updatePolicy(15, "minutes", OWNER)))
                .as("a lowering of the lifetime that waits for the audit counter holds nothing").isEmpty();
        assertThat(lowered).allSatisfy(id -> assertThat(sessions.hasEnded(id)).isTrue());
        sessions.updatePolicy(1, "days", OWNER);

        List<String> all = familiesCreated20MinutesAgo(s, PASSKEY, 3);
        assertThat(heldWhileWaitingForTheAuditCounter(s, all, () -> sessions.revokeAll(OWNER)))
                .as("a revocation of every session that waits for the audit counter holds nothing").isEmpty();
        assertThat(all).allSatisfy(id -> assertThat(sessions.hasEnded(id)).isTrue());

        List<String> one = familiesCreated20MinutesAgo(s, PASSKEY, 1);
        assertThat(heldWhileWaitingForTheAuditCounter(s, one, () -> sessions.revokeFamily(one.getFirst(), OWNER)))
                .as("a revocation of one session that waits for the audit counter holds nothing").isEmpty();
        assertThat(sessions.hasEnded(one.getFirst())).isTrue();

        List<String> keys = livePasskeys(s, 2);
        List<String> closed = familiesCreated20MinutesAgo(s, PASSKEY, 3);
        assertThat(heldWhileWaitingForTheAuditCounter(s, closed, () -> passkeys.revoke(keys.getFirst(), null, OWNER)))
                .as("closing a passkey that waits for the audit counter holds nothing").isEmpty();
        assertThat(closed).allSatisfy(id -> assertThat(sessions.hasEnded(id)).isTrue());

        List<String> reset = familiesCreated20MinutesAgo(s, PASSKEY, 3);
        assertThat(heldWhileWaitingForTheAuditCounter(s, reset, () -> passkeys.issueCode(CLI, true)))
                .as("the passkey reset that waits for the audit counter holds nothing").isEmpty();
        assertThat(reset).allSatisfy(id -> assertThat(sessions.hasEnded(id)).isTrue());
    }

    /**
     * Runs {@code first} and then {@code second} while a second connection holds the audit counter, so that both wait for it in
     * this order, lets the counter go, and returns the failure of each (null when it ended normally).
     *
     * <p>The holder locks the counter row without writing it ({@code FOR UPDATE}), so the row keeps its version: the first
     * operation waits for the holder while it holds the tuple lock of that version, and the second one waits for that tuple
     * lock, that is for the first operation. When the holder commits, the first one writes the row it waited for and the
     * second one then waits for the first one's commit, so they run in the order they queued. A holder that wrote the row
     * would leave a new version at its commit: both waiters would let the old version go and race for the new one, and
     * either could win.
     */
    private static List<@Nullable Throwable> queuedOnTheAuditCounter(Scenario s, Runnable first, Runnable second)
            throws Exception {
        HeldTransaction<Integer> counter = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT name FROM id_counter WHERE name = 'OWNER_AUDIT' FOR UPDATE").query(String.class).list().size());
        int holder = counter.awaitHeld();
        Future<Boolean> one = Parallel.start(() -> {
            first.run();
            return Boolean.TRUE;
        });
        int firstWaiter = waiterFor(s, holder);
        Future<Boolean> two = Parallel.start(() -> {
            second.run();
            return Boolean.TRUE;
        });
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), firstWaiter);
        counter.release();
        List<@Nullable Throwable> ended = new ArrayList<>();
        for (Future<?> call : List.of(one, two)) {
            try {
                call.get(60, TimeUnit.SECONDS);
                ended.add(null);
            } catch (ExecutionException failure) {
                ended.add(failure.getCause());
            }
        }
        return ended;
    }

    /**
     * The backend that waits for a lock of {@code holder}, once there is one (the first operation, queued on the counter): the
     * second operation is then waited for until it waits for this backend, that is until it is queued behind the first one and
     * not merely waiting somewhere in the database.
     */
    private static int waiterFor(Scenario s, int holder) {
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        return s.ctx().jdbc().sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                + "AND :holder = ANY (pg_blocking_pids(pid))").param("holder", holder).query(Integer.class).single();
    }

    @Test
    @DisplayName("ASB-LOCK-02: closing a passkey queued on the audit counter before a lowering of the lifetime, or before a revocation of every session, never deadlocks: both end, the passkey families are revoked as PASSKEY_CHANGED, the other families are capped or revoked, and each operation writes its one audit row (the revocation counts what it revoked)")
    void auditCounterFirst_passkeyCloseAndSessionOperationsNeverDeadlock(Scenario s) throws Exception {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        AdminSessionRepository repository = s.bean(AdminSessionRepository.class);
        PasskeyService passkeys = s.bean(PasskeyService.class);

        List<String> keys = livePasskeys(s, 3);
        List<String> passkeyFamilies = familiesCreated20MinutesAgo(s, PASSKEY, 3);
        List<String> tokenFamilies = familiesCreated20MinutesAgo(s, TOKEN, 1);
        int policyRows = audit(s, "SESSION_POLICY_SET").size();
        assertThat(queuedOnTheAuditCounter(s, () -> passkeys.revoke(keys.getFirst(), null, OWNER),
                () -> sessions.updatePolicy(15, "minutes", OWNER))).containsExactly(null, null);
        assertThat(passkeyFamilies).allSatisfy(id -> assertThat(repository.findFamily(id).orElseThrow()
                .revocationReason()).isEqualTo(AdminSessionRevocationReason.PASSKEY_CHANGED));
        assertThat(sessions.hasEnded(tokenFamilies.getFirst())).as("the lowering ended the token family").isTrue();
        assertThat(repository.findFamily(tokenFamilies.getFirst()).orElseThrow().revokedAt()).isNull();
        assertThat(audit(s, "SESSION_POLICY_SET")).hasSize(policyRows + 1).last().isEqualTo("ttlMinutes=15");
        sessions.updatePolicy(1, "days", OWNER);

        List<String> morePasskeyFamilies = familiesCreated20MinutesAgo(s, PASSKEY, 3);
        List<String> moreTokenFamilies = familiesCreated20MinutesAgo(s, TOKEN, 2);
        assertThat(queuedOnTheAuditCounter(s, () -> passkeys.revoke(keys.get(1), null, OWNER),
                () -> sessions.revokeAll(OWNER))).containsExactly(null, null);
        assertThat(morePasskeyFamilies).allSatisfy(id -> assertThat(repository.findFamily(id).orElseThrow()
                .revocationReason()).isEqualTo(AdminSessionRevocationReason.PASSKEY_CHANGED));
        assertThat(moreTokenFamilies).allSatisfy(id -> assertThat(repository.findFamily(id).orElseThrow()
                .revocationReason()).isEqualTo(AdminSessionRevocationReason.REVOKED_ALL));
        assertThat(audit(s, "SESSION_REVOKED_ALL")).last().as("the revocation counts the families it revoked")
                .isEqualTo("revoked=2");
    }

    @Test
    @DisplayName("ASB-LOCK-03: a revocation of one session whose family another path revokes while it waits for the family row is refused with CONFLICT CONCURRENT_MODIFICATION and writes no audit row; the family keeps the other revocation")
    void auditCounterFirst_aSessionRevokedElsewhereIsNotAuditedAsRevokedByTheOwner(Scenario s) throws Exception {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        AdminSessionRepository repository = s.bean(AdminSessionRepository.class);
        String family = familiesCreated20MinutesAgo(s, PASSKEY, 1).getFirst();
        int revokedRows = audit(s, "SESSION_REVOKED").size();

        HeldTransaction<Boolean> logout = HeldTransaction.start(s.ctx(), () -> {
            sessions.revokeOnLogout(family, null);
            return Boolean.TRUE;
        });
        int holder = logout.awaitHeld();
        Future<Boolean> revoke = Parallel.start(() -> {
            sessions.revokeFamily(family, OWNER);
            return Boolean.TRUE;
        });
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        logout.release();
        assertThatThrownBy(() -> revoke.get(60, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
                .isInstanceOfSatisfying(ConflictException.class,
                        conflict -> assertThat(conflict.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
        assertThat(audit(s, "SESSION_REVOKED")).hasSize(revokedRows);
        assertThat(repository.findFamily(family).orElseThrow().revocationReason())
                .isEqualTo(AdminSessionRevocationReason.LOGOUT);

        sessions.revokeFamily(family, OWNER);
        assertThat(audit(s, "SESSION_REVOKED")).as("a family that is already revoked is left as it is, unaudited")
                .hasSize(revokedRows);
    }

    @Test
    @DisplayName("ASB-LOCK-04: a change of the lifetime is written only while the policy still holds the limit it read: a write of the policy row that commits while the change waits for it refuses the change with CONFLICT CONCURRENT_MODIFICATION, and no audit row is left")
    void auditCounterFirst_aPolicyWrittenElsewhereRefusesTheChange(Scenario s) throws Exception {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        AdminSessionRepository repository = s.bean(AdminSessionRepository.class);
        int policyRows = audit(s, "SESSION_POLICY_SET").size();

        HeldTransaction<Boolean> elsewhere = HeldTransaction.start(s.ctx(), () -> {
            repository.updatePolicy(60, "cli:owner", s.bean(TestClock.class).instant());
            return Boolean.TRUE;
        });
        int holder = elsewhere.awaitHeld();
        Future<?> change = Parallel.start(() -> sessions.updatePolicy(15, "minutes", OWNER));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        elsewhere.release();
        assertThatThrownBy(() -> change.get(60, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
                .isInstanceOfSatisfying(ConflictException.class,
                        conflict -> assertThat(conflict.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
        assertThat(sessions.currentPolicy().ttlMinutes()).isEqualTo(60);
        assertThat(audit(s, "SESSION_POLICY_SET")).hasSize(policyRows);
    }

    @Test
    @DisplayName("ASB-LOCK-05: pruning locks and re-verifies each admin_session_family row before deleting child tokens so a concurrent revocation entering the retention window preserves both family and tokens")
    void pruneConcurrentWithRevocationPreservesFamilyAndTokens(Scenario s) throws Exception {
        AdminSessionRepository repository = s.bean(AdminSessionRepository.class);
        String familyId = "a" + UUID.randomUUID().toString().substring(1);
        Instant longAgo = Instant.parse("1999-06-01T00:00:00Z");
        Instant cutoff = longAgo.plus(Duration.ofDays(10));
        String tokenHash = org.veridger.domain.value.Sha256.ofText("admin-retention-" + familyId).hex();
        s.ctx().tx(() -> {
            repository.insertFamily(new AdminSessionRepository.FamilyRow(familyId, OWNER.value(), "owner",
                    AdminSignInMethod.PASSKEY,
                    null, CLIENT, org.veridger.domain.value.Sha256.ofText(CLIENT).hex(),
                    longAgo.minus(Duration.ofDays(1)), longAgo.minus(Duration.ofDays(1)), longAgo, null, null, null));
            repository.insertToken(new AdminSessionRepository.TokenRow(tokenHash, familyId,
                    longAgo.minus(Duration.ofDays(1)), null));
            return Boolean.TRUE;
        });

        try {
            HeldTransaction<Boolean> revoking = HeldTransaction.start(s.ctx(), () -> repository.revokeFamily(
                    familyId, cutoff.plusSeconds(60), OWNER.value(), AdminSessionRevocationReason.REUSE_DETECTED));
            int holder = revoking.awaitHeld();
            Future<AdminSessionRepository.PruneResult> prune = Parallel.start(() -> s.ctx().tx(() ->
                    repository.pruneExpiredAndRevoked(cutoff, 200)));
            LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
            revoking.release();

            AdminSessionRepository.PruneResult result = prune.get(60, TimeUnit.SECONDS);
            assertThat(result.deletedFamilies()).isZero();
            assertThat(result.deletedTokens()).isZero();
            assertThat(repository.findFamily(familyId)).isPresent().get()
                    .extracting(AdminSessionRepository.FamilyRow::revocationReason)
                    .isEqualTo(AdminSessionRevocationReason.REUSE_DETECTED);
            assertThat(repository.findToken(tokenHash)).as("child admin session token must be preserved during retention")
                    .isPresent();
        } finally {
            // Remove the historical-timestamp test fixture so later tests in the shared schema see no pre-2000 rows.
            s.ctx().tx(() -> {
                s.ctx().jdbc().sql("DELETE FROM admin_session_token WHERE family_id = :id").param("id", familyId).update();
                s.ctx().jdbc().sql("DELETE FROM admin_session_family WHERE family_id = :id").param("id", familyId).update();
                return Boolean.TRUE;
            });
        }
    }

    @Test
    @DisplayName("admin session pruning locks unrotated tokens before family rows so concurrent restore and policy expiry capping never deadlock")
    void pruneAndRestoreWithPolicyCapNeverDeadlock(Scenario s) throws Exception {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        AdminSessionRepository repository = s.bean(AdminSessionRepository.class);
        TestClock clock = s.bean(TestClock.class);
        Instant now = clock.instant();
        // Create a session 20 days ago under a 30-day policy so lowering the policy to 15 minutes moves its expiry
        // past the 1-day retention cutoff immediately.
        sessions.updatePolicy(30, "days", OWNER);
        clock.set(now.minus(Duration.ofDays(20)));
        AdminSessionService.IssuedSession issued = sessions.createSession(OWNER, "owner", PASSKEY, CLIENT);
        clock.set(now);
        sessions.updatePolicy(15, "minutes", OWNER);

        String tokenHash = org.veridger.domain.value.Sha256.ofText(issued.rawToken()).hex();
        Instant cutoff = now.minus(AdminSessionService.MIN_RETENTION);

        // Hold the unrotated token row (as restoreAndRotate does before touchFamily), then start pruneExpiredAndRevoked:
        // prune must wait on the token without holding admin_session_family, so locking the family inside the holder
        // succeeds immediately without a deadlock.
        HeldTransaction<Boolean> tokenHolder = HeldTransaction.start(s.ctx(),
                () -> repository.lockUnrotatedToken(tokenHash));
        int holder = tokenHolder.awaitHeld();
        Future<AdminSessionRepository.PruneResult> prune = Parallel.start(() -> s.ctx().tx(() ->
                repository.pruneExpiredAndRevoked(cutoff, 200)));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);

        boolean familyFreeWhilePruneWaitsOnToken = s.ctx().tx(() -> !s.ctx().jdbc()
                .sql("SELECT family_id FROM admin_session_family WHERE family_id = :id FOR UPDATE SKIP LOCKED")
                .param("id", issued.familyId()).query(String.class).list().isEmpty());
        assertThat(familyFreeWhilePruneWaitsOnToken)
                .as("prune must not hold admin_session_family while waiting for an unrotated admin_session_token")
                .isTrue();

        tokenHolder.release();
        AdminSessionRepository.PruneResult result = prune.get(60, TimeUnit.SECONDS);
        assertThat(result.deletedFamilies()).isGreaterThanOrEqualTo(1);
        assertThat(repository.findFamily(issued.familyId())).isEmpty();
        assertThat(repository.findToken(tokenHash)).isEmpty();
    }

    @Test
    @DisplayName("admin session pruning and multi-family revocations lock shared families in canonical ascending family id order without deadlocking")
    void pruneAndMultiFamilyMutationsShareAscendingFamilyOrder(Scenario s) throws Exception {
        AdminSessionRepository repository = s.bean(AdminSessionRepository.class);
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        String suffix = UUID.randomUUID().toString().substring(1);
        String low = "a" + suffix;
        String middle = "b" + suffix;
        String high = "c" + suffix;
        Instant base = s.bean(TestClock.class).instant().plus(Duration.ofHours(1));
        Instant cutoff = base.plus(Duration.ofDays(10));
        // Insert three live families whose last_seen_at / expires_at are ordered high -> middle -> low (opposite of id ASC).
        s.ctx().tx(() -> {
            repository.insertFamily(new AdminSessionRepository.FamilyRow(high, OWNER.value(), "owner",
                    AdminSignInMethod.PASSKEY,
                    null, CLIENT, org.veridger.domain.value.Sha256.ofText(CLIENT).hex(),
                    base.minus(Duration.ofHours(4)), base.minus(Duration.ofMinutes(1)), base, null, null, null));
            repository.insertFamily(new AdminSessionRepository.FamilyRow(middle, OWNER.value(), "owner",
                    AdminSignInMethod.PASSKEY,
                    null, CLIENT, org.veridger.domain.value.Sha256.ofText(CLIENT).hex(),
                    base.minus(Duration.ofHours(4)), base.minus(Duration.ofMinutes(2)), base.plusSeconds(60),
                    null, null, null));
            repository.insertFamily(new AdminSessionRepository.FamilyRow(low, OWNER.value(), "owner",
                    AdminSignInMethod.PASSKEY,
                    null, CLIENT, org.veridger.domain.value.Sha256.ofText(CLIENT).hex(),
                    base.minus(Duration.ofHours(4)), base.minus(Duration.ofMinutes(3)), base.plusSeconds(120),
                    null, null, null));
            return Boolean.TRUE;
        });

        HeldTransaction<Integer> middleRow = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT family_id FROM admin_session_family WHERE family_id = :id FOR UPDATE")
                .param("id", middle).query(String.class).list().size());
        int holder = middleRow.awaitHeld();
        Future<AdminSessionRepository.PruneResult> prune = Parallel.start(() -> s.ctx().tx(() ->
                repository.pruneExpiredAndRevoked(cutoff, 200)));
        int pruning = waiterFor(s, holder);
        Future<Integer> revokeAll = Parallel.start(() -> sessions.revokeAll(OWNER));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), pruning);
        middleRow.release();

        assertThat(prune.get(60, TimeUnit.SECONDS).deletedFamilies()).isGreaterThanOrEqualTo(3);
        assertThat(revokeAll.get(60, TimeUnit.SECONDS)).isGreaterThanOrEqualTo(0);
        assertThat(repository.findFamily(low)).isEmpty();
        assertThat(repository.findFamily(middle)).isEmpty();
        assertThat(repository.findFamily(high)).isEmpty();
    }

    @Test
    @DisplayName("admin session pruning skips a family whose unrotated token is rotated concurrently instead of deleting a freshly rotated family")
    void pruneSkipsFamilyWhenUnrotatedTokenRotatesConcurrently(Scenario s) throws Exception {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        AdminSessionRepository repository = s.bean(AdminSessionRepository.class);
        TestClock clock = s.bean(TestClock.class);
        Instant now = clock.instant();
        AdminSessionService.IssuedSession issued = sessions.createSession(OWNER, "owner", PASSKEY, CLIENT);
        String tokenHash = org.veridger.domain.value.Sha256.ofText(issued.rawToken()).hex();
        Instant futureCutoff = issued.expiresAt().plus(Duration.ofDays(2));

        HeldTransaction<Boolean> rotating = HeldTransaction.start(s.ctx(),
                () -> repository.markTokenRotated(tokenHash, now));
        int holder = rotating.awaitHeld();
        Future<AdminSessionRepository.PruneResult> prune = Parallel.start(() -> s.ctx().tx(() ->
                repository.pruneExpiredAndRevoked(futureCutoff, 200)));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        rotating.release();

        AdminSessionRepository.PruneResult result = prune.get(60, TimeUnit.SECONDS);
        assertThat(result.deletedFamilies()).isZero();
        assertThat(repository.findFamily(issued.familyId())).isPresent();
    }
}
