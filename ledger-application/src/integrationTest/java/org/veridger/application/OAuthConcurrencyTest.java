// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthRefreshToken;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.LockWaits;

/**
 * OAP-11 and OAP-12: the OAuth paths that meet on the same rows. The meetings are made deterministic by the locks of
 * the database (a connection holds a row, the operations under test are waited for in {@code pg_stat_activity}), not by
 * the clock. No test retries a deadlock.
 *
 * <ul>
 * <li>OAP-11: a code exchange and the revocation of its client. The exchange locks the client row (live) before it
 * consumes the code, so whichever of the two takes the client row first, no token family of a revoked client is left
 * live: the revocation that comes second revokes the new family, and an exchange that comes second is refused.</li>
 * <li>OAP-12: the pruning of the token families and the revocation of every family of a client lock the family rows one
 * at a time in the order of their ids, whatever plan the database chooses for either statement, so they never
 * deadlock.</li>
 * </ul>
 */
@LedgerServiceTest
class OAuthConcurrencyTest {

    private static final String REDIRECT = "https://client.example.test/cb";
    private static final Duration DEADLINE = Duration.ofSeconds(30);

    private static int waiterFor(Scenario s, int holder) {
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        return s.ctx().jdbc().sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                + "AND :holder = ANY (pg_blocking_pids(pid))").param("holder", holder).query(Integer.class).single();
    }

    /** Waits until the operation ended or waits for a lock that {@code holder} holds. */
    private static void awaitDoneOrWaitingFor(Scenario s, Future<?> operation, int holder) {
        await().atMost(DEADLINE).pollInterval(Duration.ofMillis(10))
                .until(() -> operation.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), holder) > 0);
    }

    private static List<OAuthTokenFamily> liveFamiliesOf(Scenario s, String clientId) {
        return s.bean(OAuthTokenRepository.class).findLiveFamilies(s.bean(TestClock.class).instant()).stream()
                .filter(family -> family.clientId().equals(clientId)).toList();
    }

    private static <T> T outcome(Future<T> future) throws Exception {
        try {
            return future.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            throw new AssertionError("the operation failed", failure.getCause());
        }
    }

    @Test
    @DisplayName("OAP-11: a client revocation that runs while a code exchange of the client is under way leaves no live family: the revocation waits for the exchange and revokes the family it made")
    void revocationDuringExchangeRevokesTheNewFamily(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));

        HeldTransaction<Integer> codeRow = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT id FROM oauth_auth_code WHERE code_hash = :hash FOR UPDATE")
                .param("hash", Sha256.ofText(code).hex()).query(Long.class).list().size());
        int holder = codeRow.awaitHeld();
        Future<TokenOutcome> exchange = Parallel.start(() -> OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null));
        int exchanging = waiterFor(s, holder);
        Future<Integer> revocation = Parallel.start(() -> s.bean(OAuthAdminService.class)
                .revokeClient(clientId, OAuthFlows.OWNER));
        awaitDoneOrWaitingFor(s, revocation, exchanging);
        codeRow.release();

        TokenOutcome exchanged = outcome(exchange);
        assertThat(outcome(revocation)).as("families the revocation revoked").isEqualTo(1);
        assertThat(exchanged).isInstanceOf(TokenOutcome.Issued.class);
        assertThat(liveFamiliesOf(s, clientId)).isEmpty();
        assertThat(s.bean(OAuthTokenService.class).authenticateAccessToken(
                ((TokenOutcome.Issued) exchanged).accessToken(), OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI))
                .isEmpty();
    }

    @Test
    @DisplayName("OAP-11: a code exchange that starts while a client revocation is under way waits for it and is refused as invalid_client; its code stays unused and no family is made")
    void exchangeDuringRevocationIsRefused(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String first = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        OAuthFlows.exchange(s, clientId, first, REDIRECT, OAuthFlows.VERIFIER, null);
        String existingFamily = liveFamiliesOf(s, clientId).getFirst().familyId();
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));

        HeldTransaction<Integer> familyRow = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT family_id FROM oauth_token_family WHERE family_id = :id FOR UPDATE")
                .param("id", existingFamily).query(String.class).list().size());
        int holder = familyRow.awaitHeld();
        Future<Integer> revocation = Parallel.start(() -> s.bean(OAuthAdminService.class)
                .revokeClient(clientId, OAuthFlows.OWNER));
        int revoking = waiterFor(s, holder);
        Future<TokenOutcome> exchange = Parallel.start(() -> OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null));
        awaitDoneOrWaitingFor(s, exchange, revoking);
        familyRow.release();

        assertThat(outcome(revocation)).isEqualTo(1);
        assertThat(outcome(exchange)).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT));
        assertThat(liveFamiliesOf(s, clientId)).isEmpty();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM oauth_auth_code WHERE code_hash = :hash "
                + "AND consumed_at IS NULL AND family_id IS NULL").param("hash", Sha256.ofText(code).hex())
                .query(Long.class).single()).isEqualTo(1L);
    }

    private static OAuthTokenFamily expiredFamily(String familyId, String clientId, Instant expiresAt) {
        return new OAuthTokenFamily(familyId, clientId, AuthorId.of("oauth:prune-race"), OAuthFlows.RESOURCE_URI,
                "mcp:tools offline_access", OAuthFlows.OWNER.value(), expiresAt.minus(Duration.ofDays(30)),
                expiresAt.minus(Duration.ofDays(30)), expiresAt, null, null, null);
    }

    @Test
    @DisplayName("OAP-12: the pruning and the revocation of every family of a client lock the shared family rows in one order and never deadlock, even when the database reads the rows of one by their ids and of the other by their expiry")
    void pruneAndClientRevocationNeverDeadlock(Scenario s) throws Exception {
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        OAuthTokenRepository families = s.bean(OAuthTokenRepository.class);
        String suffix = UUID.randomUUID().toString().substring(1);
        String low = "a" + suffix;
        String middle = "b" + suffix;
        String high = "c" + suffix;
        Instant longAgo = Instant.parse("2001-01-01T00:00:00Z");
        // ids in the order low, middle, high; expiry in the order high, middle, low
        families.insertFamily(expiredFamily(high, clientId, longAgo));
        families.insertFamily(expiredFamily(middle, clientId, longAgo.plus(Duration.ofDays(1))));
        families.insertFamily(expiredFamily(low, clientId, longAgo.plus(Duration.ofDays(2))));
        Instant cutoff = longAgo.plus(Duration.ofDays(10));

        HeldTransaction<Integer> middleRow = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT family_id FROM oauth_token_family WHERE family_id = :id FOR UPDATE")
                .param("id", middle).query(String.class).list().size());
        int holder = middleRow.awaitHeld();
        // index plans: the pruning reads the rows by their id (primary key), the revocation by their expiry
        Future<OAuthTokenRepository.PruneResult> prune = Parallel.start(() -> s.ctx().tx(() -> {
            s.ctx().jdbc().sql("SET LOCAL enable_seqscan = off").update();
            s.ctx().jdbc().sql("SET LOCAL enable_bitmapscan = off").update();
            return families.pruneExpiredAndRevoked(cutoff, 200);
        }));
        int pruning = waiterFor(s, holder);
        Future<Integer> revocation = Parallel.start(() -> s.ctx().tx(() -> {
            s.ctx().jdbc().sql("SET LOCAL enable_seqscan = off").update();
            s.ctx().jdbc().sql("SET LOCAL enable_bitmapscan = off").update();
            return s.bean(OAuthAdminService.class).revokeClient(clientId, OAuthFlows.OWNER);
        }));
        awaitDoneOrWaitingFor(s, revocation, pruning);
        middleRow.release();

        assertThat(outcome(prune).deletedFamilies()).isEqualTo(3);
        assertThat(outcome(revocation)).as("the pruning removed the families first").isZero();
        assertThat(families.findFamily(low)).isEmpty();
        assertThat(families.findFamily(middle)).isEmpty();
        assertThat(families.findFamily(high)).isEmpty();
    }

    @Test
    @DisplayName("OAP-18: pruning locks and re-verifies each oauth_token_family row before deleting child refresh tokens so a concurrent revocation entering the retention window preserves both family and refresh tokens")
    void pruneConcurrentWithRevocationPreservesFamilyAndRefreshTokens(Scenario s) throws Exception {
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        OAuthTokenRepository families = s.bean(OAuthTokenRepository.class);
        String familyId = "r" + UUID.randomUUID().toString().substring(1);
        Instant longAgo = Instant.parse("2000-06-01T00:00:00Z");
        Instant cutoff = longAgo.plus(Duration.ofDays(10));
        String tokenHash = Sha256.ofText("refresh-retention-" + familyId).hex();
        s.bean(TransactionTemplate.class).executeWithoutResult(_ -> {
            families.insertFamily(expiredFamily(familyId, clientId, longAgo));
            families.insertRefreshToken(new OAuthRefreshToken(tokenHash, familyId, longAgo.minus(Duration.ofDays(1)), null));
        });

        try {
            HeldTransaction<Boolean> revoking = HeldTransaction.start(s.ctx(), () -> families.revokeFamily(
                    familyId, cutoff.plusSeconds(60), OAuthFlows.OWNER.value(), OAuthRevocationReason.OWNER_REVOKED));
            int holder = revoking.awaitHeld();
            Future<OAuthTokenRepository.PruneResult> prune = Parallel.start(() -> s.ctx().tx(() ->
                    families.pruneExpiredAndRevoked(cutoff, 200)));
            LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
            revoking.release();

            OAuthTokenRepository.PruneResult result = outcome(prune);
            assertThat(result.deletedFamilies()).isZero();
            assertThat(result.deletedTokens()).isZero();
            assertThat(families.findFamily(familyId)).isPresent().get()
                    .extracting(OAuthTokenFamily::revokedAt).isEqualTo(cutoff.plusSeconds(60));
            assertThat(families.findRefreshToken(tokenHash)).as("child refresh token must be preserved during retention")
                    .isPresent();
        } finally {
            // Remove the historical-timestamp test fixture so later tests in the shared schema see no pre-2001 rows.
            s.bean(TransactionTemplate.class).executeWithoutResult(_ -> {
                s.ctx().jdbc().sql("DELETE FROM oauth_refresh_token WHERE family_id = :id").param("id", familyId).update();
                s.ctx().jdbc().sql("DELETE FROM oauth_token_family WHERE family_id = :id").param("id", familyId).update();
            });
        }
    }

    @Test
    @DisplayName("OAP-19: multi-project OAuth consent closes every existing live session_grant across all projects before acquiring Counter.SESSION_GRANT so id_counter is never held while waiting for a later project's grant row")
    void consentApproveAcquiresAllSessionGrantLocksBeforeCounter(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        String projectA = s.projectId();
        String projectB = s.otherProject();
        String firstProject = projectA.compareTo(projectB) <= 0 ? projectA : projectB;
        String secondProject = projectA.compareTo(projectB) <= 0 ? projectB : projectA;
        String author = "oauth:lockorder-" + UUID.randomUUID().toString().substring(0, 8);
        s.grant(author, firstProject, "issue");
        s.grant(author, secondProject, "issue");

        HeldTransaction<Integer> secondGrant = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT id FROM session_grant WHERE author_id = :author AND project_id = :project "
                        + "AND grant_scope = 'ISSUE' AND revoked_at IS NULL FOR UPDATE")
                .param("author", author).param("project", secondProject).query(Long.class).list().size());
        int holder = secondGrant.awaitHeld();
        assertThat(holder).isPositive();

        Future<OAuthConsentService.ApprovalHandoff> approving = Parallel.start(() -> consent.approve(
                new ApproveCommand(OAuthFlows.query(clientId, REDIRECT, null), author, List.of(
                        new ProjectGrantSelection(secondProject, List.of("issue")),
                        new ProjectGrantSelection(firstProject, List.of("issue"))), "lock-order consent"),
                OAuthFlows.OWNER));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);

        // While approve waits on secondProject's session_grant (after closing firstProject's), SESSION_GRANT counter must be free
        String counterName = s.ctx().tx(() -> s.ctx().jdbc()
                .sql("SELECT name FROM id_counter WHERE name = 'SESSION_GRANT' FOR UPDATE NOWAIT")
                .query(String.class).single());
        assertThat(counterName).isEqualTo("SESSION_GRANT");

        secondGrant.release();
        assertThat(outcome(approving).issuedGrants()).isEqualTo(2);
    }

    @Test
    @DisplayName("refresh token exchange acquires the parent token family lock before rotating the child refresh token so concurrent pruning and refresh never invert locks or deadlock")
    void refreshAndPruneShareFamilyBeforeTokenLockOrder(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        TokenOutcome.Issued issued = (TokenOutcome.Issued) OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null);
        String familyId = liveFamiliesOf(s, clientId).getFirst().familyId();
        String tokenHash = Sha256.ofText(Objects.requireNonNull(issued.refreshToken())).hex();
        OAuthTokenRepository families = s.bean(OAuthTokenRepository.class);
        Instant futureCutoff = s.bean(TestClock.class).instant().plus(Duration.ofDays(60));

        // Hold the family row while a refresh starts; refresh must wait on the family without holding the refresh token.
        HeldTransaction<Boolean> pruning = HeldTransaction.start(s.ctx(), () -> {
            s.ctx().jdbc().sql("SELECT family_id FROM oauth_token_family WHERE family_id = :id FOR UPDATE")
                    .param("id", familyId).query(String.class).list();
            return Boolean.TRUE;
        });
        int holder = pruning.awaitHeld();
        Future<TokenOutcome> refresh = Parallel.start(() -> OAuthFlows.refresh(s, clientId, issued.refreshToken(), null));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);

        boolean tokenUnlockedWhileRefreshWaitsOnFamily = s.ctx().tx(() -> !s.ctx().jdbc()
                .sql("SELECT token_hash FROM oauth_refresh_token WHERE token_hash = :hash FOR UPDATE SKIP LOCKED")
                .param("hash", tokenHash).query(String.class).list().isEmpty());
        assertThat(tokenUnlockedWhileRefreshWaitsOnFamily)
                .as("refresh must not hold oauth_refresh_token while waiting for oauth_token_family")
                .isTrue();

        // Now run real pruneExpiredAndRevoked behind the same family lock: both refresh and prune wait on family_id
        // in the same parent-before-child order, so releasing the holder completes both with zero deadlock.
        Future<OAuthTokenRepository.PruneResult> prune = Parallel.start(() -> s.ctx().tx(() ->
                families.pruneExpiredAndRevoked(futureCutoff, 200)));
        awaitDoneOrWaitingFor(s, prune, holder);
        pruning.release();

        TokenOutcome refreshOutcome = outcome(refresh);
        OAuthTokenRepository.PruneResult pruneOutcome = outcome(prune);
        assertThat(refreshOutcome).isInstanceOfAny(TokenOutcome.Issued.class, TokenOutcome.Rejected.class);
        assertThat(pruneOutcome.deletedFamilies()).isGreaterThanOrEqualTo(1);
        assertThat(families.findFamily(familyId)).isEmpty();
    }
}
