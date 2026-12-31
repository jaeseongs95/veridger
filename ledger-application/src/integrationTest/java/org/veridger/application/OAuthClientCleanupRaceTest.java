// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.value.AuthorId;
import org.veridger.testing.database.LockWaits;
import org.veridger.testplatform.database.StoredRows;

/**
 * LKO-04 to LKO-06: the retention cleanup of the unused dynamically registered clients meets a consent for the same client
 * and the revocation of the client. The meetings are made deterministic by the locks of the database (a connection holds
 * a transaction open, the operation under test is waited for in {@code pg_stat_activity}), not by the clock. No test
 * retries a deadlock or a failed statement.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthClientCleanupRaceTest {

    private static final String REDIRECT = "http://127.0.0.1:43210/cleanup";
    private static final Duration RETENTION = Duration.ofHours(1);
    private static final Duration DEADLINE = Duration.ofSeconds(30);

    /** A dynamically registered client that nothing used, registered two hours ago (before the cutoff of the cleanup). */
    private static String unusedOldClient(LedgerAppContext ctx) {
        String clientId = OAuthFlows.dynamicPublicClient(ctx, REDIRECT);
        TestClock clock = ctx.bean(TestClock.class);
        clock.set(clock.instant().plus(Duration.ofHours(2)));
        return clientId;
    }

    private static ApproveCommand consentFor(String clientId) {
        return new ApproveCommand(OAuthFlows.query(clientId, REDIRECT, null),
                "oauth:cleanup-" + UUID.randomUUID().toString().substring(0, 8), List.of(), null);
    }

    private static long count(LedgerAppContext ctx, String sql, String clientId) {
        return ctx.jdbc().sql(sql).param("id", clientId).query(Long.class).single();
    }

    private static long codesOf(LedgerAppContext ctx, String clientId) {
        return count(ctx, "SELECT COUNT(*) FROM oauth_auth_code WHERE client_id = :id", clientId);
    }

    private static long grantAudits(LedgerAppContext ctx, String clientId) {
        return count(ctx, "SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_GRANT_ISSUED' AND subject LIKE '%|' || :id",
                clientId);
    }

    private static Object outcome(Future<?> future) throws Exception {
        try {
            return future.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            return failure.getCause();
        }
    }

    private static int waiterFor(LedgerAppContext ctx, int holder) {
        LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        return ctx.jdbc().sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                + "AND :holder = ANY (pg_blocking_pids(pid))").param("holder", holder).query(Integer.class).single();
    }

    /** Waits until the operation ended or waits for a lock that {@code holder} holds. */
    private static void awaitDoneOrWaitingFor(LedgerAppContext ctx, Future<?> operation, int holder) {
        await().atMost(DEADLINE).pollInterval(Duration.ofMillis(10))
                .until(() -> operation.isDone() || LockWaits.waitingFor(ctx.jdbc(), holder) > 0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8400")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("LKO-04: a consent for a client that the cleanup is deleting waits for the cleanup and is refused as NOT_FOUND oauth_client: no code, no audit row and no database error are left, and the client is gone")
    void consentBehindTheCleanupIsRefusedCleanly(LedgerAppContext ctx) throws Exception {
        String clientId = unusedOldClient(ctx);
        Instant cutoff = ctx.bean(TestClock.class).instant().minus(RETENTION);
        HeldTransaction<Integer> cleanup = HeldTransaction.start(ctx,
                () -> ctx.bean(OAuthClientRepository.class).deleteUnusedDynamic(cutoff, 1000));
        int holder = cleanup.awaitHeld();
        Future<ApprovalHandoff> consent = Parallel.start(() -> ctx.bean(OAuthConsentService.class)
                .approve(consentFor(clientId), OAuthFlows.OWNER));
        awaitDoneOrWaitingFor(ctx, consent, holder);
        assertThat(cleanup.release()).as("the cleanup deleted the client").isPositive();

        assertThat(outcome(consent)).isInstanceOfSatisfying(LookupException.class, refused -> {
            assertThat(refused.code()).isEqualTo(LookupCode.NOT_FOUND);
            assertThat(refused.args()).containsExactly("oauth_client", clientId);
        });
        assertThat(ctx.bean(OAuthClientRepository.class).findByClientId(clientId)).isEmpty();
        assertThat(codesOf(ctx, clientId)).isZero();
        assertThat(grantAudits(ctx, clientId)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8401")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("LKO-05: a cleanup that meets a consent for the same client still open waits for it and keeps the client the consent used: the cleanup ends without an error, the consent's code and audit row stay")
    void cleanupBehindAConsentKeepsTheClient(LedgerAppContext ctx) throws Exception {
        String clientId = unusedOldClient(ctx);
        HeldTransaction<ApprovalHandoff> consent = HeldTransaction.start(ctx, () -> ctx.bean(OAuthConsentService.class)
                .approve(consentFor(clientId), OAuthFlows.OWNER));
        int holder = consent.awaitHeld();
        Future<OAuthPruner.Run> cleanup = Parallel.start(() -> ctx.bean(OAuthPruner.class).prune(RETENTION));
        awaitDoneOrWaitingFor(ctx, cleanup, holder);
        assertThat(consent.release().rawHandoff()).isNotBlank();

        assertThat(outcome(cleanup)).as("the cleanup ends").isInstanceOf(OAuthPruner.Run.class);
        assertThat(ctx.bean(OAuthClientRepository.class).findByClientId(clientId)).isPresent();
        assertThat(codesOf(ctx, clientId)).isEqualTo(1L);
        assertThat(grantAudits(ctx, clientId)).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8402")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("LKO-06: a cleanup that removes the last expired family of a client and then the client, and a revocation of that client, never deadlock: both end, the family and the client are removed, and the revocation writes its audit row")
    void cleanupAndClientRevocationNeverDeadlock(LedgerAppContext ctx) throws Exception {
        String clientId = unusedOldClient(ctx);
        Instant now = ctx.bean(TestClock.class).instant();
        String familyId = UUID.randomUUID().toString();
        Instant expired = now.minus(Duration.ofMinutes(90));
        ctx.txVoid(() -> ctx.bean(OAuthTokenRepository.class).insertFamily(new OAuthTokenFamily(familyId, clientId,
                AuthorId.of("oauth:cleanup-race"), OAuthFlows.RESOURCE_URI, "mcp:tools offline_access",
                OAuthFlows.OWNER.value(), expired.minus(Duration.ofDays(1)), expired.minus(Duration.ofDays(1)), expired,
                null, null, null)));
        long revokedRows = count(ctx, "SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_CLIENT_REVOKED' "
                + "AND subject = :id", clientId);

        HeldTransaction<Integer> clientRow = HeldTransaction.start(ctx, () -> ctx.jdbc()
                .sql("SELECT client_id FROM oauth_client WHERE client_id = :id FOR UPDATE")
                .param("id", clientId).query(String.class).list().size());
        int holder = clientRow.awaitHeld();
        Future<Integer> revocation = Parallel.start(() -> ctx.bean(OAuthAdminService.class)
                .revokeClient(clientId, OAuthFlows.OWNER));
        int revoking = waiterFor(ctx, holder);
        Future<OAuthPruner.Run> cleanup = Parallel.start(() -> ctx.bean(OAuthPruner.class).prune(RETENTION));
        awaitDoneOrWaitingFor(ctx, cleanup, revoking);
        clientRow.release();

        assertThat(outcome(cleanup)).as("the cleanup ends").isInstanceOf(OAuthPruner.Run.class);
        assertThat(outcome(revocation)).as("the cleanup removed the family first").isEqualTo(0);
        assertThat(ctx.bean(OAuthTokenRepository.class).findFamily(familyId)).isEmpty();
        assertThat(ctx.bean(OAuthClientRepository.class).findByClientId(clientId)).isEmpty();
        assertThat(count(ctx, "SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_CLIENT_REVOKED' "
                + "AND subject = :id", clientId)).isEqualTo(revokedRows + 1);
    }
}
