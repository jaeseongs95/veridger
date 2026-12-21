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
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.ClientCredentials;
import org.veridger.application.oauth.OAuthTokenService.RevokeOutcome;
import org.veridger.application.oauth.OAuthTokenService.RevokeRequest;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.LockWaits;

/**
 * OCV-01 .. OCV-05: two uses of one OAuth credential at the same time. The meeting is made deterministic by the row
 * locks of the database: a connection holds the row both operations need, the first operation is seen waiting for it in
 * {@code pg_stat_activity}, the second is seen waiting for the first, and then the row is let go, so the first always
 * goes first. Nothing is timed and no deadlock or failure is retried.
 */
@LedgerServiceTest
class OAuthConcurrentUseTest {

    private static final String REDIRECT = "https://client.example.test/concurrent";
    private static final Duration DEADLINE = Duration.ofSeconds(30);

    private static int waiterFor(Scenario s, int holder) {
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        return s.ctx().jdbc().sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                + "AND :holder = ANY (pg_blocking_pids(pid))").param("holder", holder).query(Integer.class).single();
    }

    /** Waits until the operation waits for a lock that {@code holder} holds; fails if it ended instead. */
    private static void awaitWaitingFor(Scenario s, Future<?> operation, int holder) {
        await().atMost(DEADLINE).pollInterval(Duration.ofMillis(10))
                .until(() -> operation.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), holder) > 0);
        assertThat(operation).as("the second operation waits instead of ending").isNotDone();
    }

    private static <T> T outcome(Future<T> future) throws Exception {
        try {
            return future.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            throw new AssertionError("the operation failed", failure.getCause());
        }
    }

    private static List<OAuthTokenFamily> familiesOf(Scenario s, String clientId) {
        return s.bean(OAuthTokenRepository.class).findAllFamiliesOrdered().stream()
                .filter(family -> family.clientId().equals(clientId)).toList();
    }

    private static long refreshTokensOf(Scenario s, String familyId) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM oauth_refresh_token WHERE family_id = :id")
                .param("id", familyId).query(Long.class).single();
    }

    private static boolean accepted(Scenario s, String accessToken) {
        return s.bean(OAuthTokenService.class).authenticateAccessToken(accessToken, OAuthFlows.ISSUER,
                OAuthFlows.RESOURCE_URI).isPresent();
    }

    private static HeldTransaction<Integer> holdRow(Scenario s, String sql, String id) {
        return HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc().sql(sql).param("id", id).query(String.class)
                .list().size());
    }

    private static RevokeOutcome revoke(Scenario s, String clientId, String token) {
        return s.bean(OAuthTokenService.class).revoke(new RevokeRequest(token, "refresh_token",
                new ClientCredentials(null, clientId, null), OAuthFlows.POLICY));
    }

    @Test
    @DisplayName("OCV-01: one authorization code exchanged twice at the same time issues tokens once; the second exchange is refused as invalid_grant and revokes the family of the first as CODE_REPLAY")
    void oneCodeExchangedTwiceAtOnce(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));

        // both exchanges read the unused code without a lock and then lock the client row: the held row lines them up
        HeldTransaction<Integer> clientRow = holdRow(s,
                "SELECT client_id FROM oauth_client WHERE client_id = :id FOR UPDATE", clientId);
        int holder = clientRow.awaitHeld();
        Future<TokenOutcome> first = Parallel.start(() -> OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null));
        int firstPid = waiterFor(s, holder);
        Future<TokenOutcome> second = Parallel.start(() -> OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null));
        awaitWaitingFor(s, second, firstPid);
        clientRow.release();

        TokenOutcome won = outcome(first);
        TokenOutcome lost = outcome(second);
        assertThat(won).isInstanceOf(TokenOutcome.Issued.class);
        assertThat(lost).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        List<OAuthTokenFamily> families = familiesOf(s, clientId);
        assertThat(families).as("one family for the one code").hasSize(1);
        OAuthTokenFamily family = families.getFirst();
        assertThat(family.revocationReason()).isEqualTo(OAuthRevocationReason.CODE_REPLAY);
        assertThat(family.revokedBy()).isEqualTo("oauth:code-replay");
        assertThat(s.ctx().jdbc().sql("SELECT family_id FROM oauth_auth_code WHERE code_hash = :hash")
                .param("hash", Sha256.ofText(code).hex()).query(String.class).single()).isEqualTo(family.familyId());
        TokenOutcome.Issued issued = (TokenOutcome.Issued) won;
        assertThat(accepted(s, issued.accessToken())).as("the access token of the replayed code").isFalse();
        assertThat(OAuthFlows.refresh(s, clientId, Objects.requireNonNull(issued.refreshToken()), null))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
    }

    @Test
    @DisplayName("OCV-02: one refresh token used twice at the same time rotates once; the second use is refused as invalid_grant and revokes the whole family as REUSE_DETECTED, so the tokens the first use issued stop working too")
    void oneRefreshTokenUsedTwiceAtOnce(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        TokenOutcome.Issued start = (TokenOutcome.Issued) OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null);
        String startRefresh = Objects.requireNonNull(start.refreshToken());
        String familyId = familiesOf(s, clientId).getFirst().familyId();

        HeldTransaction<Integer> tokenRow = holdRow(s,
                "SELECT token_hash FROM oauth_refresh_token WHERE token_hash = :id FOR UPDATE",
                Sha256.ofText(startRefresh).hex());
        int holder = tokenRow.awaitHeld();
        Future<TokenOutcome> first = Parallel.start(() -> OAuthFlows.refresh(s, clientId, startRefresh, null));
        int firstPid = waiterFor(s, holder);
        Future<TokenOutcome> second = Parallel.start(() -> OAuthFlows.refresh(s, clientId, startRefresh,
                null));
        awaitWaitingFor(s, second, firstPid);
        tokenRow.release();

        TokenOutcome won = outcome(first);
        assertThat(won).isInstanceOf(TokenOutcome.Issued.class);
        assertThat(outcome(second)).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        OAuthTokenFamily family = s.bean(OAuthTokenRepository.class).findFamily(familyId).orElseThrow();
        assertThat(family.revocationReason()).isEqualTo(OAuthRevocationReason.REUSE_DETECTED);
        assertThat(family.revokedBy()).isEqualTo("oauth:reuse-guard");
        assertThat(refreshTokensOf(s, familyId)).as("the first token and the one rotation").isEqualTo(2);
        TokenOutcome.Issued rotated = (TokenOutcome.Issued) won;
        assertThat(accepted(s, rotated.accessToken())).isFalse();
        assertThat(accepted(s, start.accessToken())).isFalse();
        assertThat(OAuthFlows.refresh(s, clientId, Objects.requireNonNull(rotated.refreshToken()), null))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
    }

    @Test
    @DisplayName("OCV-03: a token revocation (RFC 7009) that reaches the family before a refresh of the same token wins: the refresh is refused as invalid_grant, issues no refresh token and the family stays TOKEN_REVOKED")
    void revocationBeforeRefreshWins(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        TokenOutcome.Issued start = (TokenOutcome.Issued) OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null);
        String startRefresh = Objects.requireNonNull(start.refreshToken());
        String familyId = familiesOf(s, clientId).getFirst().familyId();

        HeldTransaction<Integer> familyRow = holdRow(s,
                "SELECT family_id FROM oauth_token_family WHERE family_id = :id FOR UPDATE", familyId);
        int holder = familyRow.awaitHeld();
        Future<RevokeOutcome> revocation = Parallel.start(() -> revoke(s, clientId, startRefresh));
        int revoking = waiterFor(s, holder);
        // the refresh rotates the token (its row is free) and then waits for the family row behind the revocation
        Future<TokenOutcome> refresh = Parallel.start(() -> OAuthFlows.refresh(s, clientId, startRefresh,
                null));
        awaitWaitingFor(s, refresh, revoking);
        familyRow.release();

        assertThat(outcome(revocation)).isEqualTo(new RevokeOutcome.Succeeded());
        assertThat(outcome(refresh)).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        OAuthTokenFamily family = s.bean(OAuthTokenRepository.class).findFamily(familyId).orElseThrow();
        assertThat(family.revocationReason()).isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
        assertThat(family.revokedBy()).isEqualTo("client:" + clientId);
        assertThat(refreshTokensOf(s, familyId)).as("no refresh token was issued").isEqualTo(1);
        assertThat(accepted(s, start.accessToken())).isFalse();
    }

    @Test
    @DisplayName("OCV-04: a token revocation (RFC 7009) that waits behind a refresh of the same token revokes the family after it, so the tokens the refresh issued stop working at once")
    void revocationAfterRefreshRevokesItsTokens(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        TokenOutcome.Issued start = (TokenOutcome.Issued) OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null);
        String startRefresh = Objects.requireNonNull(start.refreshToken());
        String familyId = familiesOf(s, clientId).getFirst().familyId();

        HeldTransaction<Integer> familyRow = holdRow(s,
                "SELECT family_id FROM oauth_token_family WHERE family_id = :id FOR UPDATE", familyId);
        int holder = familyRow.awaitHeld();
        Future<TokenOutcome> refresh = Parallel.start(() -> OAuthFlows.refresh(s, clientId, startRefresh,
                null));
        int refreshing = waiterFor(s, holder);
        Future<RevokeOutcome> revocation = Parallel.start(() -> revoke(s, clientId, startRefresh));
        awaitWaitingFor(s, revocation, refreshing);
        familyRow.release();

        TokenOutcome refreshed = outcome(refresh);
        assertThat(refreshed).isInstanceOf(TokenOutcome.Issued.class);
        assertThat(outcome(revocation)).isEqualTo(new RevokeOutcome.Succeeded());
        OAuthTokenFamily family = s.bean(OAuthTokenRepository.class).findFamily(familyId).orElseThrow();
        assertThat(family.revocationReason()).isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
        TokenOutcome.Issued issued = (TokenOutcome.Issued) refreshed;
        assertThat(accepted(s, issued.accessToken())).isFalse();
        assertThat(OAuthFlows.refresh(s, clientId, Objects.requireNonNull(issued.refreshToken()), null))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(s.bean(OAuthTokenRepository.class).findFamily(familyId).orElseThrow().revocationReason())
                .as("a refused refresh of a revoked family changes nothing").isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
    }

    private static OAuthTokenFamily expiredFamily(String familyId, String clientId, Instant expiresAt) {
        return new OAuthTokenFamily(familyId, clientId, AuthorId.of("oauth:prune-after"), OAuthFlows.RESOURCE_URI,
                "mcp:tools offline_access", OAuthFlows.OWNER.value(), expiresAt.minus(Duration.ofDays(30)),
                expiresAt.minus(Duration.ofDays(30)), expiresAt, null, null, null);
    }

    @Test
    @DisplayName("OCV-05: a pruning that waits behind the revocation of every family of a client neither deadlocks nor removes them: the families the revocation revoked are kept for their retention")
    void pruneBehindClientRevocationKeepsTheRevokedFamilies(Scenario s) throws Exception {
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

        HeldTransaction<Integer> middleRow = holdRow(s,
                "SELECT family_id FROM oauth_token_family WHERE family_id = :id FOR UPDATE", middle);
        int holder = middleRow.awaitHeld();
        // the revocation revokes the low family and waits for the middle one; the pruning then waits for the low one
        Future<Integer> revocation = Parallel.start(() -> s.ctx().tx(() -> {
            s.ctx().jdbc().sql("SET LOCAL enable_seqscan = off").update();
            s.ctx().jdbc().sql("SET LOCAL enable_bitmapscan = off").update();
            return s.bean(OAuthAdminService.class).revokeClient(clientId, OAuthFlows.OWNER);
        }));
        int revoking = waiterFor(s, holder);
        Future<OAuthTokenRepository.PruneResult> prune = Parallel.start(() -> s.ctx().tx(() -> {
            s.ctx().jdbc().sql("SET LOCAL enable_seqscan = off").update();
            s.ctx().jdbc().sql("SET LOCAL enable_bitmapscan = off").update();
            return families.pruneExpiredAndRevoked(cutoff, 200);
        }));
        awaitWaitingFor(s, prune, revoking);
        middleRow.release();

        assertThat(outcome(revocation)).isEqualTo(3);
        assertThat(outcome(prune).deletedFamilies()).as("revoked after the cutoff: kept for the retention").isZero();
        for (String id : List.of(low, middle, high)) {
            assertThat(families.findFamily(id)).as(id).hasValueSatisfying(family -> assertThat(
                    family.revocationReason()).isEqualTo(OAuthRevocationReason.CLIENT_REVOKED));
        }
    }
}
