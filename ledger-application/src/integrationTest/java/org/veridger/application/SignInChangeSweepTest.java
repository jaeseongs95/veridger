// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.ActiveSessionView;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.application.admin.AdminSessionService.RestoreStatus;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdminSessionRepository.FamilyRow;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.database.LockWaits;

/**
 * FUP-06 to FUP-08: the server revokes the admin session families that the configured sign-in no longer admits, when it
 * starts and when one of them is restored, and records it in the owner's audit trail. The schema is shared with the other
 * service tests, so each test first revokes every live family (as the lock order tests do after each test).
 */
@VeridgerKind("INT")
@LedgerServiceTest
class SignInChangeSweepTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String CLIENT = "Chrome / Windows";
    private static final SignInBinding CURRENT_TOKEN = new SignInBinding(AdminSignInMethod.TOKEN,
            "pbkdf2-sha256$600000$" + "a1".repeat(16) + "$" + "c0".repeat(32));
    private static final SignInBinding EARLIER_TOKEN = new SignInBinding(AdminSignInMethod.TOKEN,
            "pbkdf2-sha256$600000$" + "a1".repeat(16) + "$" + "e1".repeat(32));
    private static final SignInBinding OIDC = new SignInBinding(AdminSignInMethod.OIDC, "sha256$" + "0d".repeat(32));

    @AfterEach
    void revokeEverySession(Scenario s) {
        s.bean(AdminSessionService.class).revokeAll(OWNER);
    }

    private static AdminSessionService sessions(Scenario s) {
        return s.bean(AdminSessionService.class);
    }

    private static IssuedSession family(Scenario s, OwnerIdentity owner, SignInBinding signIn) {
        return sessions(s).createSession(owner, "owner", signIn, CLIENT);
    }

    private static FamilyRow row(Scenario s, String familyId) {
        return s.bean(AdminSessionRepository.class).findFamily(familyId).orElseThrow();
    }

    /** The {@code SIGN_IN_CHANGED} audit rows written after {@code afterId}, as {@code actor|subject|detail}. */
    private static List<String> auditAfter(Scenario s, long afterId) {
        List<@Nullable String> rows = s.ctx().jdbc()
                .sql("SELECT actor || '|' || subject || '|' || COALESCE(detail, '') FROM owner_audit "
                + "WHERE id > :after AND operation = :operation ORDER BY id").param("after", afterId)
                .param("operation", "SIGN_IN_CHANGED").query(String.class).list();
        List<String> out = new ArrayList<>(rows.size());
        for (String row : rows) {
            out.add(Objects.requireNonNull(row));
        }
        return out;
    }

    private static long lastAuditId(Scenario s) {
        return s.ctx().jdbc().sql("SELECT COALESCE(MAX(id), 0) FROM owner_audit").query(Long.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8714")
    @Test
    @DisplayName("FUP-06: with the admin token sign-in configured, the families of an earlier token, of OpenID Connect, of a passkey and a token family without a binding are revoked as SIGN_IN_CHANGED by the server in one operation with one audit row, and leave the list of active sessions; the family of the current token, an expired family and a revoked one are left as they are; a second run revokes nothing and writes no row")
    void fup06_familiesOfAnotherSignInAreRevokedOnceWithOneAuditRow(Scenario s) {
        AdminSessionService service = sessions(s);
        service.revokeAll(OWNER);
        // the expired family is made at the time of the test, and the clock then moves past its end: a family made earlier
        // would be older than what the pruning test of the shared schema expects to find
        TestClock clock = s.bean(TestClock.class);
        String expired = family(s, OwnerIdentity.of("oidc:https://idp.example#s"), OIDC).familyId();
        Instant now = clock.instant().plus(Duration.ofDays(1)).plus(Duration.ofMinutes(1));
        clock.set(now);
        String alreadyRevoked = family(s, OWNER, SignInBinding.ofPasskey()).familyId();
        service.revokeOnLogout(alreadyRevoked, null);
        String current = family(s, OwnerIdentity.of("token:owner"), CURRENT_TOKEN).familyId();
        List<String> other = List.of(
                family(s, OwnerIdentity.of("token:owner"), EARLIER_TOKEN).familyId(),
                family(s, OwnerIdentity.of("oidc:https://idp.example#s"), OIDC).familyId(),
                family(s, OWNER, SignInBinding.ofPasskey()).familyId(),
                family(s, OwnerIdentity.of("token:owner"),
                        new SignInBinding(AdminSignInMethod.TOKEN, null)).familyId());
        assertThat(service.overview(null).activeSessions()).extracting(ActiveSessionView::familyId)
                .containsExactlyInAnyOrder(current, other.get(0), other.get(1), other.get(2), other.get(3));
        long before = lastAuditId(s);

        assertThat(service.revokeFamiliesOfOtherSignIns(CURRENT_TOKEN)).isEqualTo(4);

        assertThat(other).allSatisfy(id -> {
            FamilyRow family = row(s, id);
            assertThat(family.revocationReason()).as(id).isEqualTo(AdminSessionRevocationReason.SIGN_IN_CHANGED);
            assertThat(family.revokedBy()).as(id).isEqualTo("system");
            assertThat(family.revokedAt()).as(id).isEqualTo(now);
        });
        assertThat(row(s, current).revokedAt()).isNull();
        assertThat(row(s, expired).revokedAt()).as("an expired family is not revoked").isNull();
        assertThat(row(s, alreadyRevoked).revocationReason()).isEqualTo(AdminSessionRevocationReason.LOGOUT);
        assertThat(service.overview(null).activeSessions()).extracting(ActiveSessionView::familyId)
                .containsExactly(current);
        assertThat(auditAfter(s, before)).containsExactly("system|admin-session|revoked=4");
        assertThat(lastAuditId(s)).as("no other audit row").isEqualTo(before + 1);

        long afterFirst = lastAuditId(s);
        assertThat(service.revokeFamiliesOfOtherSignIns(CURRENT_TOKEN)).isZero();
        assertThat(lastAuditId(s)).as("a second run writes no row").isEqualTo(afterFirst);
        assertThat(row(s, current).revokedAt()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8715")
    @Test
    @DisplayName("FUP-07: the revocation of the families of another sign-in takes the audit counter first: while a second connection holds the counter it waits and holds no session family row; after the counter is let go it revokes them")
    void fup07_theSweepTakesTheAuditCounterBeforeAnyFamilyRow(Scenario s) throws Exception {
        sessions(s).revokeAll(OWNER);
        List<String> families = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            families.add(family(s, OwnerIdentity.of("oidc:https://idp.example#s"), OIDC).familyId());
        }
        HeldTransaction<Integer> counter = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("UPDATE id_counter SET issued_no = issued_no WHERE name = 'OWNER_AUDIT'").update());
        int holder = counter.awaitHeld();
        Future<Integer> running = Parallel.start(() -> sessions(s).revokeFamiliesOfOtherSignIns(CURRENT_TOKEN));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        List<@Nullable String> free = s.ctx().tx(() -> s.ctx().jdbc()
                .sql("SELECT family_id FROM admin_session_family WHERE family_id IN (:ids) FOR UPDATE SKIP LOCKED")
                .param("ids", families).query(String.class).list());
        counter.release();

        assertThat(free).as("no family row is held while the counter is waited for")
                .containsExactlyInAnyOrderElementsOf(families);
        assertThat(running.get(60, TimeUnit.SECONDS)).isEqualTo(3);
        assertThat(families).allSatisfy(id -> assertThat(row(s, id).revocationReason())
                .isEqualTo(AdminSessionRevocationReason.SIGN_IN_CHANGED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8716")
    @Test
    @DisplayName("FUP-13: a family that another transaction signs out while the server revokes it for a changed sign-in keeps the sign-out: the revocation at the start waits for its row and then neither revokes nor counts it (the audit row names only the one it revoked), and a restore that waits for it the same way is refused without an audit row")
    void fup13_aFamilySignedOutMeanwhileIsNeitherRevokedNorRecorded(Scenario s) throws Exception {
        AdminSessionService service = sessions(s);
        service.revokeAll(OWNER);
        String signedOut = family(s, OwnerIdentity.of("oidc:https://idp.example#s"), OIDC).familyId();
        String other = family(s, OwnerIdentity.of("oidc:https://idp.example#s"), OIDC).familyId();
        long before = lastAuditId(s);
        HeldTransaction<Boolean> signOut = HeldTransaction.start(s.ctx(), () -> s.bean(AdminSessionRepository.class)
                .revokeFamily(signedOut, s.ctx().clock().instant(), "self", AdminSessionRevocationReason.LOGOUT));
        int holder = signOut.awaitHeld();
        Future<Integer> sweep = Parallel.start(() -> service.revokeFamiliesOfOtherSignIns(CURRENT_TOKEN));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        assertThat(signOut.release()).isTrue();

        assertThat(sweep.get(60, TimeUnit.SECONDS)).isEqualTo(1);
        assertThat(row(s, signedOut).revocationReason()).isEqualTo(AdminSessionRevocationReason.LOGOUT);
        assertThat(row(s, other).revocationReason()).isEqualTo(AdminSessionRevocationReason.SIGN_IN_CHANGED);
        assertThat(auditAfter(s, before)).containsExactly("system|admin-session|revoked=1");

        IssuedSession earlier = family(s, OwnerIdentity.of("token:owner"), EARLIER_TOKEN);
        long beforeRestore = lastAuditId(s);
        HeldTransaction<Boolean> secondSignOut = HeldTransaction.start(s.ctx(), () -> s.bean(
                AdminSessionRepository.class).revokeFamily(earlier.familyId(), s.ctx().clock().instant(), "self",
                        AdminSessionRevocationReason.LOGOUT));
        int secondHolder = secondSignOut.awaitHeld();
        Future<RestoreStatus> restore = Parallel.start(() -> service.restoreAndRotate(earlier.rawToken(), CLIENT,
                CURRENT_TOKEN).status());
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), secondHolder);
        assertThat(secondSignOut.release()).isTrue();

        assertThat(restore.get(60, TimeUnit.SECONDS)).isEqualTo(RestoreStatus.REJECTED);
        assertThat(row(s, earlier.familyId()).revocationReason()).isEqualTo(AdminSessionRevocationReason.LOGOUT);
        assertThat(lastAuditId(s)).as("no audit row for a family the restore did not revoke").isEqualTo(beforeRestore);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8717")
    @Test
    @DisplayName("FUP-08: a family restored under a sign-in that no longer admits it is refused, revoked as SIGN_IN_CHANGED and recorded with one audit row of the server naming the family; a second restore of it writes no row")
    void fup08_aRestoreThatRevokesForAChangedSignInIsAudited(Scenario s) {
        AdminSessionService service = sessions(s);
        IssuedSession earlier = family(s, OwnerIdentity.of("token:owner"), EARLIER_TOKEN);
        long before = lastAuditId(s);

        assertThat(service.restoreAndRotate(earlier.rawToken(), CLIENT, CURRENT_TOKEN).status())
                .isEqualTo(RestoreStatus.REJECTED);

        assertThat(row(s, earlier.familyId()).revocationReason())
                .isEqualTo(AdminSessionRevocationReason.SIGN_IN_CHANGED);
        assertThat(auditAfter(s, before)).containsExactly(
                "system|" + earlier.familyId().substring(0, 8) + "|familyId=" + earlier.familyId());
        long afterFirst = lastAuditId(s);
        assertThat(service.restoreAndRotate(earlier.rawToken(), CLIENT, CURRENT_TOKEN).status())
                .isEqualTo(RestoreStatus.REJECTED);
        assertThat(lastAuditId(s)).isEqualTo(afterFirst);
    }
}
