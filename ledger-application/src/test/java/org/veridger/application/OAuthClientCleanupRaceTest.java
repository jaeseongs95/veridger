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
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;
import org.veridger.testing.database.LockWaits;

/**
 * LKO-04 and LKO-05: the retention cleanup of the unused dynamically registered clients meets a consent for the same
 * client. The meetings are made deterministic by the locks of the database (a connection holds a transaction open, the
 * operation under test is waited for in {@code pg_stat_activity}), not by the clock. No test retries a deadlock or a failed
 * statement.
 */
@LedgerServiceTest
class OAuthClientCleanupRaceTest {

    private static final String REDIRECT = "https://client.example.test/cleanup";
    private static final Duration RETENTION = Duration.ofHours(1);
    private static final Duration DEADLINE = Duration.ofSeconds(30);

    /** A dynamically registered client that nothing used, registered two hours ago (before the cutoff of the cleanup). */
    private static String unusedOldClient(Scenario s) {
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        TestClock clock = s.bean(TestClock.class);
        clock.set(clock.instant().plus(Duration.ofHours(2)));
        return clientId;
    }

    private static ApproveCommand consentFor(String clientId) {
        return new ApproveCommand(OAuthFlows.query(clientId, REDIRECT, null),
                "oauth:cleanup-" + UUID.randomUUID().toString().substring(0, 8), List.of(), null);
    }

    private static long count(Scenario s, String sql, String clientId) {
        return s.ctx().jdbc().sql(sql).param("id", clientId).query(Long.class).single();
    }

    private static long codesOf(Scenario s, String clientId) {
        return count(s, "SELECT COUNT(*) FROM oauth_auth_code WHERE client_id = :id", clientId);
    }

    private static long grantAudits(Scenario s, String clientId) {
        return count(s, "SELECT COUNT(*) FROM owner_audit WHERE operation = 'OAUTH_GRANT_ISSUED' AND subject LIKE '%|' || :id",
                clientId);
    }

    private static Object outcome(Future<?> future) throws Exception {
        try {
            return future.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            return failure.getCause();
        }
    }

    /** Waits until the operation ended or waits for a lock that {@code holder} holds. */
    private static void awaitDoneOrWaitingFor(Scenario s, Future<?> operation, int holder) {
        await().atMost(DEADLINE).pollInterval(Duration.ofMillis(10))
                .until(() -> operation.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), holder) > 0);
    }

    @Test
    @DisplayName("LKO-04: a consent for a client that the cleanup is deleting waits for the cleanup and is refused as NOT_FOUND oauth_client: no code, no audit row and no database error are left, and the client is gone")
    void consentBehindTheCleanupIsRefusedCleanly(Scenario s) throws Exception {
        String clientId = unusedOldClient(s);
        Instant cutoff = s.bean(TestClock.class).instant().minus(RETENTION);
        HeldTransaction<Integer> cleanup = HeldTransaction.start(s.ctx(),
                () -> s.bean(OAuthClientRepository.class).deleteUnusedDynamic(cutoff, 1000));
        int holder = cleanup.awaitHeld();
        Future<ApprovalHandoff> consent = Parallel.start(() -> s.bean(OAuthConsentService.class)
                .approve(consentFor(clientId), OAuthFlows.OWNER));
        awaitDoneOrWaitingFor(s, consent, holder);
        assertThat(cleanup.release()).as("the cleanup deleted the client").isPositive();

        assertThat(outcome(consent)).isInstanceOfSatisfying(LookupException.class, refused -> {
            assertThat(refused.code()).isEqualTo(LookupCode.NOT_FOUND);
            assertThat(refused.args()).containsExactly("oauth_client", clientId);
        });
        assertThat(s.bean(OAuthClientRepository.class).findByClientId(clientId)).isEmpty();
        assertThat(codesOf(s, clientId)).isZero();
        assertThat(grantAudits(s, clientId)).isZero();
    }

    @Test
    @DisplayName("LKO-05: a cleanup that meets a consent for the same client still open waits for it and keeps the client the consent used: the cleanup ends without an error, the consent's code and audit row stay")
    void cleanupBehindAConsentKeepsTheClient(Scenario s) throws Exception {
        String clientId = unusedOldClient(s);
        HeldTransaction<ApprovalHandoff> consent = HeldTransaction.start(s.ctx(), () -> s.bean(OAuthConsentService.class)
                .approve(consentFor(clientId), OAuthFlows.OWNER));
        int holder = consent.awaitHeld();
        Future<OAuthPruner.Run> cleanup = Parallel.start(() -> s.bean(OAuthPruner.class).prune(RETENTION));
        awaitDoneOrWaitingFor(s, cleanup, holder);
        assertThat(consent.release().rawHandoff()).isNotBlank();

        assertThat(outcome(cleanup)).as("the cleanup ends").isInstanceOf(OAuthPruner.Run.class);
        assertThat(s.bean(OAuthClientRepository.class).findByClientId(clientId)).isPresent();
        assertThat(codesOf(s, clientId)).isEqualTo(1L);
        assertThat(grantAudits(s, clientId)).isEqualTo(1L);
    }
}
