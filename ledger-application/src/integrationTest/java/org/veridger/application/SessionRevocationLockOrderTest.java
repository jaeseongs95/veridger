// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.application.admin.AdminSessionService.RestoreStatus;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.admin.AdminSessionService.VerifyStatus;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdminSessionRepository.FamilyRow;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.LockWaits;

/**
 * LKO-01 .. LKO-03 and LKO-07: the revocations of a session family that the server makes itself (a family whose client changed, a token
 * used again after its rotation, a family of another sign-in) take the row of the counter {@code OWNER_AUDIT} before the
 * family row, as the owner's operations on the sessions do. The meetings are made deterministic by the locks of the database
 * (a second connection holds the counter or a row, the operation under test is waited for in {@code pg_stat_activity}, the
 * rows it holds are read from a third connection with SKIP LOCKED), not by the clock. No test retries a deadlock.
 */
@LedgerServiceTest
class SessionRevocationLockOrderTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final SignInBinding PASSKEY = SignInBinding.ofPasskey();
    private static final SignInBinding TOKEN = new SignInBinding(AdminSignInMethod.TOKEN, "2f".repeat(32));
    private static final String CLIENT = "Chrome / Windows";
    private static final String OTHER_CLIENT = "Firefox / Linux";

    /** A revocation the server makes itself: what it does to a family, and how the family and the audit trail show it. */
    private record Revocation(String name, SignInBinding signIn, Function<Scenario, Function<IssuedSession, Object>> run,
            Object answer, AdminSessionRevocationReason reason, String operation, String detail) {

        @Override
        public String toString() {
            return name;
        }
    }

    private static final List<Revocation> REVOCATIONS = List.of(
            new Revocation("a check of a session from another client", PASSKEY,
                    s -> issued -> s.bean(AdminSessionService.class).verifyAndTouch(issued.familyId(), OTHER_CLIENT)
                            .status(),
                    VerifyStatus.COMPROMISED, AdminSessionRevocationReason.CLIENT_MISMATCH, "SESSION_COMPROMISE",
                    "reason=CLIENT_MISMATCH"),
            new Revocation("a restore from another client", PASSKEY,
                    s -> issued -> s.bean(AdminSessionService.class).restoreAndRotate(issued.rawToken(), OTHER_CLIENT,
                            PASSKEY).status(),
                    RestoreStatus.COMPROMISED, AdminSessionRevocationReason.CLIENT_MISMATCH, "SESSION_COMPROMISE",
                    "reason=CLIENT_MISMATCH"),
            new Revocation("a restore with a token used again after its rotation", PASSKEY,
                    s -> issued -> s.bean(AdminSessionService.class).restoreAndRotate(issued.rawToken(), CLIENT, PASSKEY)
                            .status(),
                    RestoreStatus.COMPROMISED, AdminSessionRevocationReason.REUSE_DETECTED, "SESSION_COMPROMISE",
                    "reason=REUSE_DETECTED"),
            new Revocation("a restore of a family of another sign-in", TOKEN,
                    s -> issued -> s.bean(AdminSessionService.class).restoreAndRotate(issued.rawToken(), CLIENT, PASSKEY)
                            .status(),
                    RestoreStatus.REJECTED, AdminSessionRevocationReason.SIGN_IN_CHANGED, "SIGN_IN_CHANGED",
                    "familyId="));

    static List<Revocation> revocations() {
        return REVOCATIONS;
    }

    @AfterEach
    void resetPolicyAndSessions(Scenario s) {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        sessions.revokeAll(OWNER);
        sessions.updatePolicy(AdminSessionService.DEFAULT_TTL_MINUTES, "minutes", OWNER);
    }

    /**
     * A live family of {@code revocation} created 20 minutes ago (under the 1-day policy, so a 15-minute limit lowers it); for a
     * token used again, its token is rotated and the clock is then past the grace of the rotation.
     */
    private static IssuedSession familyFor(Scenario s, Revocation revocation) {
        TestClock clock = s.bean(TestClock.class);
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        Instant now = clock.instant();
        clock.set(now.minus(Duration.ofMinutes(20)));
        IssuedSession issued = sessions.createSession(OWNER, "owner", revocation.signIn(), CLIENT);
        clock.set(now);
        if (revocation.reason() == AdminSessionRevocationReason.REUSE_DETECTED) {
            assertThat(sessions.restoreAndRotate(issued.rawToken(), CLIENT, PASSKEY).status())
                    .isEqualTo(RestoreStatus.RESTORED);
            clock.set(now.plus(AdminSessionService.ROTATION_GRACE).plusSeconds(1));
        }
        return issued;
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

    private static long auditCounter(Scenario s) {
        return s.ctx().jdbc().sql("SELECT issued_no FROM id_counter WHERE name = 'OWNER_AUDIT'").query(Long.class).single();
    }

    private static int waiterFor(Scenario s, int holder) {
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        return s.ctx().jdbc().sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                + "AND :holder = ANY (pg_blocking_pids(pid))").param("holder", holder).query(Integer.class).single();
    }

    /** Whether a third connection cannot lock the family row at this moment (SKIP LOCKED skips a locked row). */
    private static boolean familyLocked(Scenario s, String familyId) {
        return s.ctx().tx(() -> s.ctx().jdbc()
                .sql("SELECT family_id FROM admin_session_family WHERE family_id = :id FOR UPDATE SKIP LOCKED")
                .param("id", familyId).query(String.class).list().isEmpty());
    }

    private static HeldTransaction<Integer> holdAuditCounter(Scenario s) {
        return HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("UPDATE id_counter SET issued_no = issued_no WHERE name = 'OWNER_AUDIT'").update());
    }

    private static Object outcome(Future<Object> future) throws Exception {
        try {
            return future.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            return failure.getCause();
        }
    }

    /** The family is revoked as the revocation says, and one audit row of it was added to {@code before}. */
    private static void assertRevokedAndAudited(Scenario s, Revocation revocation, String familyId, int before) {
        FamilyRow family = s.bean(AdminSessionRepository.class).findFamily(familyId).orElseThrow();
        assertThat(family.revokedAt()).as("%s: the family is revoked", revocation.name()).isNotNull();
        assertThat(family.revocationReason()).as(revocation.name()).isEqualTo(revocation.reason());
        List<String> rows = audit(s, revocation.operation());
        assertThat(rows).as("%s: one audit row", revocation.name()).hasSize(before + 1);
        assertThat(rows.getLast()).isEqualTo(detail(revocation, familyId));
    }

    /** The detail of the audit row of a revocation of {@code familyId} by the server. */
    private static String detail(Revocation revocation, String familyId) {
        return revocation.reason() == AdminSessionRevocationReason.SIGN_IN_CHANGED
                ? revocation.detail() + familyId : revocation.detail();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("revocations")
    @DisplayName("LKO-01: a revocation that the server makes itself (another client on a check or a restore, a token used again, a family of another sign-in) waits for the audit counter holding no family row, and then revokes the family and writes its audit row")
    void serverRevocationsTakeTheAuditCounterBeforeTheFamily(Revocation revocation, Scenario s) throws Exception {
        IssuedSession issued = familyFor(s, revocation);
        int before = audit(s, revocation.operation()).size();
        HeldTransaction<Integer> counter = holdAuditCounter(s);
        int holder = counter.awaitHeld();
        Future<Object> running = Parallel.start(() -> revocation.run().apply(s).apply(issued));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        boolean heldWhileWaiting = familyLocked(s, issued.familyId());
        counter.release();
        assertThat(outcome(running)).as(revocation.name()).isEqualTo(revocation.answer());
        assertThat(heldWhileWaiting).as("%s holds the family row while it waits for the audit counter",
                revocation.name()).isFalse();
        assertRevokedAndAudited(s, revocation, issued.familyId(), before);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("revocations")
    @DisplayName("LKO-02: a revocation that the server makes itself and a lowering of the lifetime that meet on the same family never deadlock: both end, the family is revoked with its audit row, and the lowering writes its own")
    void serverRevocationAndPolicyLoweringNeverDeadlock(Revocation revocation, Scenario s) throws Exception {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        IssuedSession issued = familyFor(s, revocation);
        int before = audit(s, revocation.operation()).size();
        int policyRows = audit(s, "SESSION_POLICY_SET").size();
        HeldTransaction<Integer> familyRow = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT family_id FROM admin_session_family WHERE family_id = :id FOR UPDATE")
                .param("id", issued.familyId()).query(String.class).list().size());
        int holder = familyRow.awaitHeld();
        Future<Object> revoking = Parallel.start(() -> revocation.run().apply(s).apply(issued));
        int revoker = waiterFor(s, holder);
        Future<Object> lowering = Parallel.start(() -> sessions.updatePolicy(15, "minutes", OWNER));
        // the lowering waits behind the revocation: for the counter it holds, or for the family row it is first to get
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), revoker);
        familyRow.release();

        assertThat(outcome(revoking)).as(revocation.name()).isEqualTo(revocation.answer());
        assertThat(outcome(lowering)).as("%s: the lowering ends", revocation.name())
                .isInstanceOf(AdminSessionService.SessionPolicy.class);
        assertRevokedAndAudited(s, revocation, issued.familyId(), before);
        assertThat(audit(s, "SESSION_POLICY_SET")).hasSize(policyRows + 1).last().isEqualTo("ttlMinutes=15");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("revocations")
    @DisplayName("LKO-07: a revocation that the server makes itself while a sign-out of the same family is open takes its audit number, waits for the family row and finds the family signed out: the family keeps LOGOUT and no audit row is written")
    void serverRevocationBehindASignOutRecordsThatItRevokedNothing(Revocation revocation, Scenario s) throws Exception {
        IssuedSession issued = familyFor(s, revocation);
        int before = audit(s, revocation.operation()).size();
        long counter = auditCounter(s);
        HeldTransaction<Boolean> signOut = HeldTransaction.start(s.ctx(), () -> {
            s.bean(AdminSessionService.class).revokeOnLogout(issued.familyId(), null);
            return Boolean.TRUE;
        });
        int holder = signOut.awaitHeld();
        Future<Object> revoking = Parallel.start(() -> revocation.run().apply(s).apply(issued));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        signOut.release();

        assertThat(outcome(revoking)).as(revocation.name()).isEqualTo(revocation.answer());
        assertThat(s.bean(AdminSessionRepository.class).findFamily(issued.familyId()).orElseThrow().revocationReason())
                .isEqualTo(AdminSessionRevocationReason.LOGOUT);
        assertThat(audit(s, revocation.operation())).as(revocation.name()).hasSize(before);
        assertThat(auditCounter(s)).as("%s: its audit number is left unused", revocation.name()).isEqualTo(counter + 1);
    }

    @Test
    @DisplayName("LKO-03: a restore whose token another restore rotated while it waited, longer ago than the grace, revokes the family as REUSE_DETECTED: it waits for the audit counter holding no family row, then revokes the family and writes its SESSION_COMPROMISE row")
    void reuseFoundAfterWaitingTakesTheAuditCounterBeforeTheFamily(Scenario s) throws Exception {
        AdminSessionService sessions = s.bean(AdminSessionService.class);
        TestClock clock = s.bean(TestClock.class);
        IssuedSession issued = sessions.createSession(OWNER, "owner", PASSKEY, CLIENT);
        int before = audit(s, "SESSION_COMPROMISE").size();
        Instant rotatedLongAgo = clock.instant().minus(AdminSessionService.ROTATION_GRACE).minusSeconds(5);

        HeldTransaction<Integer> counter = holdAuditCounter(s);
        int counterHolder = counter.awaitHeld();
        // another restore that rotated the token and holds the family row, not yet committed
        HeldTransaction<Integer> rotation = HeldTransaction.start(s.ctx(), () -> {
            s.ctx().jdbc().sql("UPDATE admin_session_token SET rotated_at = :at WHERE token_hash = :hash")
                    .param("at", UtcTime.toDb(rotatedLongAgo))
                    .param("hash", Sha256.ofText(issued.rawToken()).hex()).update();
            return s.ctx().jdbc()
                    .sql("SELECT family_id FROM admin_session_family WHERE family_id = :id FOR UPDATE")
                    .param("id", issued.familyId()).query(String.class).list().size();
        });
        int rotationHolder = rotation.awaitHeld();
        Future<Object> restore = Parallel.start(() -> sessions.restoreAndRotate(issued.rawToken(), CLIENT, PASSKEY)
                .status());
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), rotationHolder);
        rotation.release();
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), counterHolder);
        boolean heldWhileWaiting = familyLocked(s, issued.familyId());
        counter.release();

        assertThat(outcome(restore)).isEqualTo(RestoreStatus.COMPROMISED);
        assertThat(heldWhileWaiting).as("the restore holds the family row while it waits for the audit counter")
                .isFalse();
        FamilyRow family = s.bean(AdminSessionRepository.class).findFamily(issued.familyId()).orElseThrow();
        assertThat(family.revocationReason()).isEqualTo(AdminSessionRevocationReason.REUSE_DETECTED);
        assertThat(audit(s, "SESSION_COMPROMISE")).hasSize(before + 1).last().isEqualTo("reason=REUSE_DETECTED");
    }
}
