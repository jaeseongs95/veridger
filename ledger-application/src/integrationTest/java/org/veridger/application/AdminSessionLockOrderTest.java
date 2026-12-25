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
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.admin.PasskeyService;
import org.veridger.application.admin.PasskeyService.NewPasskey;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.LegacyPasskeys;
import org.veridger.application.support.OwnerAuditRows;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.database.LockWaits;

/**
 * ASB-LOCK-01 to ASB-LOCK-04: the order of the locks of the owner's operations on the admin sessions. Every one of them takes
 * the row of the counter {@code OWNER_AUDIT} first (its audit row), then the policy row and the session family rows. The
 * owner's operations on the passkeys use the same order, so two of them never hold rows the other one waits for. The meetings
 * are made deterministic by the lock of the database, not by the clock: a second connection holds the counter or a row, and
 * the operation under test is waited for in {@code pg_stat_activity}. The rows it holds are read from a third connection with
 * SKIP LOCKED. No test retries a deadlock.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class AdminSessionLockOrderTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final OwnerIdentity CLI = OwnerIdentity.of("cli:owner");
    private static final SignInBinding PASSKEY = SignInBinding.ofPasskey();
    private static final SignInBinding TOKEN = new SignInBinding(AdminSignInMethod.TOKEN, "1e".repeat(32));
    private static final String CLIENT = "Chrome / Windows";
    private static final String USER = "dXNlci1oYW5kbGU";

    @AfterEach
    void resetPolicyAndSessions(LedgerAppContext ctx) {
        // the sessions end at the start of the clock, wherever the test has put it
        ctx.clock().set(TestClock.START);
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        sessions.revokeAll(OWNER);
        sessions.updatePolicy(AdminSessionService.DEFAULT_TTL_MINUTES, "minutes", sessions.currentPolicy().shown(), OWNER);
    }

    private static NewPasskey passkey(String label) {
        String id = UUID.randomUUID().toString().replace("-", "");
        return new NewPasskey(id, USER, b64("cose-key-" + id), 0, 1, 0, 0, "internal", b64("attestation-" + id), label);
    }

    private static String b64(String text) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    /** The reset of the passkeys and then {@code count} live ones (as an installation from before the one-passkey rule). */
    private static List<String> livePasskeys(LedgerAppContext ctx, int count) {
        ctx.bean(PasskeyService.class).issueCode(CLI, true);
        List<NewPasskey> made = IntStream.range(0, count).mapToObj(i -> passkey("key" + i)).toList();
        made.forEach(key -> LegacyPasskeys.insert(ctx, key));
        return made.stream().map(NewPasskey::credentialId).toList();
    }

    /** Live families of {@code signIn} created 20 minutes ago (under the 1-day policy), so a 15-minute limit ends them. */
    private static List<String> familiesCreated20MinutesAgo(LedgerAppContext ctx, SignInBinding signIn, int count) {
        TestClock clock = ctx.bean(TestClock.class);
        Instant now = clock.instant();
        clock.set(now.minus(Duration.ofMinutes(20)));
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ids.add(ctx.bean(AdminSessionService.class).createSession(OWNER, "owner", signIn, CLIENT).familyId());
        }
        clock.set(now);
        return ids;
    }

    /**
     * Starts {@code operation} while a second connection holds the row of the counter {@code OWNER_AUDIT}, waits until the
     * operation waits for it, and returns what it holds at that moment: the given family rows and the policy row ({@code "policy"})
     * that a third connection cannot lock (SKIP LOCKED skips every locked row). The operation ends after the counter is let go.
     */
    private static List<String> heldWhileWaitingForTheAuditCounter(LedgerAppContext ctx, List<String> families, Runnable operation)
            throws Exception {
        HeldTransaction<Integer> counter = OwnerAuditRows.holdCounter(ctx);
        int holder = counter.awaitHeld();
        Future<Boolean> running = Parallel.start(() -> {
            operation.run();
            return Boolean.TRUE;
        });
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        List<String> held = ctx.tx(() -> {
            List<@Nullable String> free = ctx.jdbc()
                    .sql("SELECT family_id FROM admin_session_family WHERE family_id IN (:ids) FOR UPDATE SKIP LOCKED")
                    .param("ids", families).query(String.class).list();
            List<String> locked = new ArrayList<>(families.stream().filter(id -> !free.contains(id)).toList());
            if (ctx.jdbc().sql("SELECT id FROM admin_session_policy WHERE id = 1 FOR UPDATE SKIP LOCKED")
                    .query(Integer.class).list().isEmpty()) {
                locked.add("policy");
            }
            return locked;
        });
        counter.release();
        running.get(60, TimeUnit.SECONDS);
        return held;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7960")
    @Test
    @DisplayName("ASB-LOCK-01: the audit counter is the first lock of every owner operation on the admin sessions: lowering the lifetime, revoking all, revoking one, closing a passkey and the passkey reset hold no session family row and not the policy row while they wait for it")
    void auditCounterFirst_ownerSessionOperationsHoldNoFamilyWhileWaitingForTheCounter(LedgerAppContext ctx) throws Exception {
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        PasskeyService passkeys = ctx.bean(PasskeyService.class);

        List<String> lowered = familiesCreated20MinutesAgo(ctx, PASSKEY, 3);
        assertThat(heldWhileWaitingForTheAuditCounter(ctx, lowered, () -> sessions.updatePolicy(15, "minutes", sessions.currentPolicy().shown(), OWNER)))
                .as("a lowering of the lifetime that waits for the audit counter holds nothing").isEmpty();
        assertThat(lowered).allSatisfy(id -> assertThat(sessions.hasEnded(id)).isTrue());
        sessions.updatePolicy(1, "days", sessions.currentPolicy().shown(), OWNER);

        List<String> all = familiesCreated20MinutesAgo(ctx, PASSKEY, 3);
        assertThat(heldWhileWaitingForTheAuditCounter(ctx, all, () -> sessions.revokeAll(OWNER)))
                .as("a revocation of every session that waits for the audit counter holds nothing").isEmpty();
        assertThat(all).allSatisfy(id -> assertThat(sessions.hasEnded(id)).isTrue());

        List<String> one = familiesCreated20MinutesAgo(ctx, PASSKEY, 1);
        assertThat(heldWhileWaitingForTheAuditCounter(ctx, one, () -> sessions.revokeFamily(one.getFirst(), OWNER)))
                .as("a revocation of one session that waits for the audit counter holds nothing").isEmpty();
        assertThat(sessions.hasEnded(one.getFirst())).isTrue();

        List<String> keys = livePasskeys(ctx, 2);
        List<String> closed = familiesCreated20MinutesAgo(ctx, PASSKEY, 3);
        assertThat(heldWhileWaitingForTheAuditCounter(ctx, closed, () -> passkeys.revoke(keys.getFirst(), null, OWNER)))
                .as("closing a passkey that waits for the audit counter holds nothing").isEmpty();
        assertThat(closed).allSatisfy(id -> assertThat(sessions.hasEnded(id)).isTrue());

        List<String> reset = familiesCreated20MinutesAgo(ctx, PASSKEY, 3);
        assertThat(heldWhileWaitingForTheAuditCounter(ctx, reset, () -> passkeys.issueCode(CLI, true)))
                .as("the passkey reset that waits for the audit counter holds nothing").isEmpty();
        assertThat(reset).allSatisfy(id -> assertThat(sessions.hasEnded(id)).isTrue());
    }

    /**
     * Runs {@code first} and then {@code second} while a second connection holds the audit counter, so that both wait for it in
     * this order, and lets the counter go. An operation that fails (a deadlock, for one) fails the test.
     *
     * <p>The holder locks the counter row without writing it ({@code FOR UPDATE}), so the row keeps its version: the first
     * operation waits for the holder while it holds the tuple lock of that version, and the second one waits for that tuple
     * lock, that is for the first operation. When the holder commits, the first one writes the row it waited for and the
     * second one then waits for the first one's commit, so they run in the order they queued. A holder that wrote the row
     * would leave a new version at its commit: both waiters would let the old version go and race for the new one, and
     * either could win.
     */
    private static void queueOnTheAuditCounter(LedgerAppContext ctx, Runnable first, Runnable second)
            throws Exception {
        HeldTransaction<Integer> counter = HeldTransaction.start(ctx, () -> ctx.jdbc()
                .sql("SELECT name FROM id_counter WHERE name = 'OWNER_AUDIT' FOR UPDATE").query(String.class).list().size());
        counter.commitBeforeBoth(Executors.callable(first, Boolean.TRUE), Executors.callable(second, Boolean.TRUE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7961")
    @Test
    @DisplayName("ASB-LOCK-02: closing a passkey queued on the audit counter before a lowering of the lifetime, or before a revocation of every session, never deadlocks: both end, the passkey families are revoked as PASSKEY_CHANGED, the other families are capped or revoked, and each operation writes its one audit row (the revocation counts what it revoked)")
    void auditCounterFirst_passkeyCloseAndSessionOperationsNeverDeadlock(LedgerAppContext ctx) throws Exception {
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        PasskeyService passkeys = ctx.bean(PasskeyService.class);

        List<String> keys = livePasskeys(ctx, 3);
        List<String> passkeyFamilies = familiesCreated20MinutesAgo(ctx, PASSKEY, 3);
        List<String> tokenFamilies = familiesCreated20MinutesAgo(ctx, TOKEN, 1);
        int policyRows = OwnerAuditRows.details(ctx, "SESSION_POLICY_SET").size();
        queueOnTheAuditCounter(ctx, () -> passkeys.revoke(keys.getFirst(), null, OWNER),
                () -> sessions.updatePolicy(15, "minutes", sessions.currentPolicy().shown(), OWNER));
        assertThat(passkeyFamilies).allSatisfy(id -> assertThat(repository.findFamily(id).orElseThrow()
                .revocationReason()).isEqualTo(AdminSessionRevocationReason.PASSKEY_CHANGED));
        assertThat(sessions.hasEnded(tokenFamilies.getFirst())).as("the lowering ended the token family").isTrue();
        assertThat(repository.findFamily(tokenFamilies.getFirst()).orElseThrow().revokedAt()).isNull();
        assertThat(OwnerAuditRows.details(ctx, "SESSION_POLICY_SET")).hasSize(policyRows + 1).last().isEqualTo("ttlMinutes=15");
        sessions.updatePolicy(1, "days", sessions.currentPolicy().shown(), OWNER);

        List<String> morePasskeyFamilies = familiesCreated20MinutesAgo(ctx, PASSKEY, 3);
        List<String> moreTokenFamilies = familiesCreated20MinutesAgo(ctx, TOKEN, 2);
        queueOnTheAuditCounter(ctx, () -> passkeys.revoke(keys.get(1), null, OWNER), () -> sessions.revokeAll(OWNER));
        assertThat(morePasskeyFamilies).allSatisfy(id -> assertThat(repository.findFamily(id).orElseThrow()
                .revocationReason()).isEqualTo(AdminSessionRevocationReason.PASSKEY_CHANGED));
        assertThat(moreTokenFamilies).allSatisfy(id -> assertThat(repository.findFamily(id).orElseThrow()
                .revocationReason()).isEqualTo(AdminSessionRevocationReason.REVOKED_ALL));
        assertThat(OwnerAuditRows.details(ctx, "SESSION_REVOKED_ALL")).last().as("the revocation counts the families it revoked")
                .isEqualTo("revoked=2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7962")
    @Test
    @DisplayName("ASB-LOCK-03: a revocation of one session whose family another path revokes while it waits for the family row is refused with CONFLICT CONCURRENT_MODIFICATION and writes no audit row; the family keeps the other revocation")
    void auditCounterFirst_aSessionRevokedElsewhereIsNotAuditedAsRevokedByTheOwner(LedgerAppContext ctx) throws Exception {
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        String family = familiesCreated20MinutesAgo(ctx, PASSKEY, 1).getFirst();
        int revokedRows = OwnerAuditRows.details(ctx, "SESSION_REVOKED").size();

        HeldTransaction<Boolean> logout = HeldTransaction.start(ctx, () -> {
            sessions.revokeOnLogout(family, null);
            return Boolean.TRUE;
        });
        int holder = logout.awaitHeld();
        Future<Boolean> revoke = Parallel.start(() -> {
            sessions.revokeFamily(family, OWNER);
            return Boolean.TRUE;
        });
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        logout.release();
        assertThatThrownBy(() -> revoke.get(60, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
                .isInstanceOfSatisfying(ConflictException.class,
                        conflict -> assertThat(conflict.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
        assertThat(OwnerAuditRows.details(ctx, "SESSION_REVOKED")).hasSize(revokedRows);
        assertThat(repository.findFamily(family).orElseThrow().revocationReason())
                .isEqualTo(AdminSessionRevocationReason.LOGOUT);

        sessions.revokeFamily(family, OWNER);
        assertThat(OwnerAuditRows.details(ctx, "SESSION_REVOKED")).as("a family that is already revoked is left as it is, unaudited")
                .hasSize(revokedRows);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7963")
    @Test
    @DisplayName("ASB-LOCK-04: a change of the lifetime is written only while the policy still holds the limit it read: a write of the policy row that commits while the change waits for it refuses the change with CONFLICT CONCURRENT_MODIFICATION, and no audit row is left")
    void auditCounterFirst_aPolicyWrittenElsewhereRefusesTheChange(LedgerAppContext ctx) throws Exception {
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        int policyRows = OwnerAuditRows.details(ctx, "SESSION_POLICY_SET").size();

        HeldTransaction<Boolean> elsewhere = HeldTransaction.start(ctx, () -> {
            repository.updatePolicy(60, "cli:owner", ctx.bean(TestClock.class).instant());
            return Boolean.TRUE;
        });
        int holder = elsewhere.awaitHeld();
        Future<?> change = Parallel.start(() -> sessions.updatePolicy(15, "minutes", sessions.currentPolicy().shown(), OWNER));
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        elsewhere.release();
        assertThatThrownBy(() -> change.get(60, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).cause()
                .isInstanceOfSatisfying(ConflictException.class,
                        conflict -> assertThat(conflict.code()).isEqualTo(ConflictCode.CONCURRENT_MODIFICATION));
        assertThat(sessions.currentPolicy().ttlMinutes()).isEqualTo(60);
        assertThat(OwnerAuditRows.details(ctx, "SESSION_POLICY_SET")).hasSize(policyRows);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7964")
    @Test
    @DisplayName("ASB-LOCK-05: pruning locks and re-verifies each admin_session_family row before deleting child tokens so a concurrent revocation entering the retention window preserves both family and tokens")
    void pruneConcurrentWithRevocationPreservesFamilyAndTokens(LedgerAppContext ctx) throws Exception {
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        String familyId = "a" + UUID.randomUUID().toString().substring(1);
        Instant longAgo = Instant.parse("1999-06-01T00:00:00Z");
        Instant cutoff = longAgo.plus(Duration.ofDays(10));
        String tokenHash = org.veridger.domain.value.Sha256.ofText("admin-retention-" + familyId).hex();
        ctx.tx(() -> {
            repository.insertFamily(new AdminSessionRepository.FamilyRow(familyId, OWNER.value(), "owner",
                    AdminSignInMethod.PASSKEY,
                    null, CLIENT, org.veridger.domain.value.Sha256.ofText(CLIENT).hex(),
                    longAgo.minus(Duration.ofDays(1)), longAgo.minus(Duration.ofDays(1)), longAgo, null, null, null));
            repository.insertToken(new AdminSessionRepository.TokenRow(tokenHash, familyId,
                    longAgo.minus(Duration.ofDays(1)), null));
            return Boolean.TRUE;
        });

        try {
            HeldTransaction<Boolean> revoking = HeldTransaction.start(ctx, () -> repository.revokeFamily(
                    familyId, cutoff.plusSeconds(60), OWNER.value(), AdminSessionRevocationReason.REUSE_DETECTED));
            AdminSessionRepository.PruneResult result = revoking.commitBefore(() -> ctx.tx(() ->
                    repository.pruneExpiredAndRevoked(cutoff, 200)));
            assertThat(result.deletedFamilies()).isZero();
            assertThat(result.deletedTokens()).isZero();
            assertThat(repository.findFamily(familyId)).isPresent().get()
                    .extracting(AdminSessionRepository.FamilyRow::revocationReason)
                    .isEqualTo(AdminSessionRevocationReason.REUSE_DETECTED);
            assertThat(repository.findToken(tokenHash)).as("child admin session token must be preserved during retention")
                    .isPresent();
        } finally {
            // Remove the historical-timestamp test fixture so later tests in the shared schema see no pre-2000 rows.
            ctx.tx(() -> {
                ctx.jdbc().sql("DELETE FROM admin_session_token WHERE family_id = :id").param("id", familyId).update();
                ctx.jdbc().sql("DELETE FROM admin_session_family WHERE family_id = :id").param("id", familyId).update();
                return Boolean.TRUE;
            });
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7965")
    @Test
    @DisplayName("admin session pruning locks unrotated tokens before family rows so concurrent restore and policy expiry capping never deadlock")
    void pruneAndRestoreWithPolicyCapNeverDeadlock(LedgerAppContext ctx) throws Exception {
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        TestClock clock = ctx.bean(TestClock.class);
        Instant now = clock.instant();
        // Create a session 20 days ago under a 30-day policy so lowering the policy to 15 minutes moves its expiry
        // past the 1-day retention cutoff immediately.
        sessions.updatePolicy(30, "days", sessions.currentPolicy().shown(), OWNER);
        clock.set(now.minus(Duration.ofDays(20)));
        AdminSessionService.IssuedSession issued = sessions.createSession(OWNER, "owner", PASSKEY, CLIENT);
        clock.set(now);
        sessions.updatePolicy(15, "minutes", sessions.currentPolicy().shown(), OWNER);

        String tokenHash = org.veridger.domain.value.Sha256.ofText(issued.rawToken()).hex();
        Instant cutoff = now.minus(AdminSessionService.MIN_RETENTION);

        // Hold the unrotated token row (as restoreAndRotate does before touchFamily), then start pruneExpiredAndRevoked:
        // prune must wait on the token without holding admin_session_family, so locking the family inside the holder
        // succeeds immediately without a deadlock.
        HeldTransaction<Boolean> tokenHolder = HeldTransaction.start(ctx,
                () -> repository.lockUnrotatedToken(tokenHash));
        int holder = tokenHolder.awaitHeld();
        Future<AdminSessionRepository.PruneResult> prune = Parallel.start(() -> ctx.tx(() ->
                repository.pruneExpiredAndRevoked(cutoff, 200)));
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);

        boolean familyFreeWhilePruneWaitsOnToken = ctx.tx(() -> !ctx.jdbc()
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7966")
    @Test
    @DisplayName("admin session pruning and multi-family revocations lock shared families in canonical ascending family id order without deadlocking")
    void pruneAndMultiFamilyMutationsShareAscendingFamilyOrder(LedgerAppContext ctx) throws Exception {
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        String suffix = UUID.randomUUID().toString().substring(1);
        String low = "a" + suffix;
        String middle = "b" + suffix;
        String high = "c" + suffix;
        Instant base = ctx.bean(TestClock.class).instant().plus(Duration.ofHours(1));
        Instant cutoff = base.plus(Duration.ofDays(10));
        // Insert three live families whose last_seen_at / expires_at are ordered high -> middle -> low (opposite of id ASC).
        ctx.tx(() -> {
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

        HeldTransaction<Integer> middleRow = HeldTransaction.start(ctx, () -> ctx.jdbc()
                .sql("SELECT family_id FROM admin_session_family WHERE family_id = :id FOR UPDATE")
                .param("id", middle).query(String.class).list().size());
        HeldTransaction.Met<AdminSessionRepository.PruneResult, Integer> met = middleRow.commitBeforeBoth(
                () -> ctx.tx(() -> repository.pruneExpiredAndRevoked(cutoff, 200)), () -> sessions.revokeAll(OWNER));

        assertThat(met.first().deletedFamilies()).isGreaterThanOrEqualTo(3);
        assertThat(repository.findFamily(low)).isEmpty();
        assertThat(repository.findFamily(middle)).isEmpty();
        assertThat(repository.findFamily(high)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7967")
    @Test
    @DisplayName("admin session pruning skips a family whose unrotated token is rotated concurrently instead of deleting a freshly rotated family")
    void pruneSkipsFamilyWhenUnrotatedTokenRotatesConcurrently(LedgerAppContext ctx) throws Exception {
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        TestClock clock = ctx.bean(TestClock.class);
        Instant now = clock.instant();
        AdminSessionService.IssuedSession issued = sessions.createSession(OWNER, "owner", PASSKEY, CLIENT);
        String tokenHash = org.veridger.domain.value.Sha256.ofText(issued.rawToken()).hex();
        Instant futureCutoff = issued.expiresAt().plus(Duration.ofDays(2));

        HeldTransaction<Boolean> rotating = HeldTransaction.start(ctx,
                () -> repository.markTokenRotated(tokenHash, now));
        AdminSessionRepository.PruneResult result = rotating.commitBefore(() -> ctx.tx(() ->
                repository.pruneExpiredAndRevoked(futureCutoff, 200)));
        assertThat(result.deletedFamilies()).isZero();
        assertThat(repository.findFamily(issued.familyId())).isPresent();
    }
}
