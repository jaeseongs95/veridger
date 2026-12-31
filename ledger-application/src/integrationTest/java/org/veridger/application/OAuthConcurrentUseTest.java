// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.ClientCredentials;
import org.veridger.application.oauth.OAuthTokenService.RevokeOutcome;
import org.veridger.application.oauth.OAuthTokenService.RevokeRequest;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.Sha256;
import org.veridger.testplatform.database.StoredRows;

/**
 * OCV-01 to OCV-05: two uses of one OAuth credential at the same time. The meeting is made deterministic by the row
 * locks of the database: a connection holds the row both operations need, the first operation is seen waiting for it in
 * {@code pg_stat_activity}, the second is seen waiting for the first, and then the row is let go, so the first always
 * goes first. Nothing is timed and no deadlock or failure is retried.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthConcurrentUseTest {

    private static final String REDIRECT = "https://client.example.test/concurrent";

    private static List<OAuthTokenFamily> familiesOf(LedgerAppContext ctx, String clientId) {
        return ctx.bean(OAuthTokenRepository.class).findAllFamiliesOrdered().stream()
                .filter(family -> family.clientId().equals(clientId)).toList();
    }

    private static long refreshTokensOf(LedgerAppContext ctx, String familyId) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM oauth_refresh_token WHERE family_id = :id")
                .param("id", familyId).query(Long.class).single();
    }

    private static boolean accepted(LedgerAppContext ctx, String accessToken) {
        return ctx.bean(OAuthTokenService.class).authenticateAccessToken(accessToken, OAuthFlows.ISSUER,
                OAuthFlows.RESOURCE_URI).isPresent();
    }

    private static RevokeOutcome revoke(LedgerAppContext ctx, String clientId, String token) {
        return ctx.bean(OAuthTokenService.class).revoke(new RevokeRequest(token, "refresh_token",
                new ClientCredentials(null, clientId, null), OAuthFlows.POLICY));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8411")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OCV-01: one authorization code exchanged twice at the same time issues tokens once; the second exchange is refused as invalid_grant and revokes the family of the first as CODE_REPLAY")
    void oneCodeExchangedTwiceAtOnce(LedgerAppContext ctx, @TempDir Path keys) throws Exception {
        OAuthFlows.Approved approved = OAuthFlows.approved(ctx, keys, REDIRECT, null);
        String clientId = approved.clientId();

        // both exchanges read the unused code without a lock and then lock the client row: the held row lines them up
        HeldTransaction.Met<TokenOutcome, TokenOutcome> met = OAuthFlows.holdClient(ctx, clientId).commitBeforeBoth(
                () -> approved.exchange(ctx, null), () -> approved.exchange(ctx, null));

        TokenOutcome won = met.first();
        TokenOutcome lost = met.second();
        assertThat(won).isInstanceOf(TokenOutcome.Issued.class);
        assertThat(lost).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        List<OAuthTokenFamily> families = familiesOf(ctx, clientId);
        assertThat(families).as("one family for the one code").hasSize(1);
        OAuthTokenFamily family = families.getFirst();
        assertThat(family.revocationReason()).isEqualTo(OAuthRevocationReason.CODE_REPLAY);
        assertThat(family.revokedBy()).isEqualTo("oauth:code-replay");
        assertThat(ctx.jdbc().sql("SELECT family_id FROM oauth_auth_code WHERE code_hash = :hash")
                .param("hash", Sha256.ofText(approved.code()).hex()).query(String.class).single())
                .isEqualTo(family.familyId());
        TokenOutcome.Issued issued = (TokenOutcome.Issued) won;
        assertThat(accepted(ctx, issued.accessToken())).as("the access token of the replayed code").isFalse();
        assertThat(OAuthFlows.refresh(ctx, clientId, Objects.requireNonNull(issued.refreshToken()), null))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8412")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OCV-02: one refresh token used twice at the same time rotates once; the second use is refused as invalid_grant and revokes the whole family as REUSE_DETECTED, so the tokens the first use issued stop working too")
    void oneRefreshTokenUsedTwiceAtOnce(LedgerAppContext ctx, @TempDir Path keys) throws Exception {
        OAuthFlows.Connection start = OAuthFlows.connected(ctx, keys, REDIRECT);
        String clientId = start.clientId();
        String startRefresh = Objects.requireNonNull(start.issued().refreshToken());

        HeldTransaction.Met<TokenOutcome, TokenOutcome> met = OAuthFlows.holdRefreshToken(ctx, startRefresh).commitBeforeBoth(
                () -> OAuthFlows.refresh(ctx, clientId, startRefresh, null),
                () -> OAuthFlows.refresh(ctx, clientId, startRefresh, null));

        TokenOutcome won = met.first();
        assertThat(won).isInstanceOf(TokenOutcome.Issued.class);
        assertThat(met.second()).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        OAuthTokenFamily family = ctx.bean(OAuthTokenRepository.class).findFamily(start.familyId()).orElseThrow();
        assertThat(family.revocationReason()).isEqualTo(OAuthRevocationReason.REUSE_DETECTED);
        assertThat(family.revokedBy()).isEqualTo("oauth:reuse-guard");
        assertThat(refreshTokensOf(ctx, start.familyId())).as("the first token and the one rotation").isEqualTo(2);
        TokenOutcome.Issued rotated = (TokenOutcome.Issued) won;
        assertThat(accepted(ctx, rotated.accessToken())).isFalse();
        assertThat(accepted(ctx, start.issued().accessToken())).isFalse();
        assertThat(OAuthFlows.refresh(ctx, clientId, Objects.requireNonNull(rotated.refreshToken()), null))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8413")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OCV-03: a token revocation (RFC 7009) that reaches the family before a refresh of the same token wins: the refresh is refused as invalid_grant, issues no refresh token and the family stays TOKEN_REVOKED")
    void revocationBeforeRefreshWins(LedgerAppContext ctx, @TempDir Path keys) throws Exception {
        OAuthFlows.Connection start = OAuthFlows.connected(ctx, keys, REDIRECT);
        String clientId = start.clientId();
        String startRefresh = Objects.requireNonNull(start.issued().refreshToken());

        // the refresh rotates the token (its row is free) and then waits for the family row behind the revocation
        HeldTransaction.Met<RevokeOutcome, TokenOutcome> met = OAuthFlows.holdFamily(ctx, start.familyId()).commitBeforeBoth(
                () -> revoke(ctx, clientId, startRefresh), () -> OAuthFlows.refresh(ctx, clientId, startRefresh, null));

        assertThat(met.first()).isEqualTo(new RevokeOutcome.Succeeded());
        assertThat(met.second()).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        OAuthTokenFamily family = ctx.bean(OAuthTokenRepository.class).findFamily(start.familyId()).orElseThrow();
        assertThat(family.revocationReason()).isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
        assertThat(family.revokedBy()).isEqualTo("client:" + clientId);
        assertThat(refreshTokensOf(ctx, start.familyId())).as("no refresh token was issued").isEqualTo(1);
        assertThat(accepted(ctx, start.issued().accessToken())).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8414")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OCV-04: a token revocation (RFC 7009) that waits behind a refresh of the same token revokes the family after it, so the tokens the refresh issued stop working at once")
    void revocationAfterRefreshRevokesItsTokens(LedgerAppContext ctx, @TempDir Path keys) throws Exception {
        OAuthFlows.Connection start = OAuthFlows.connected(ctx, keys, REDIRECT);
        String clientId = start.clientId();
        String familyId = start.familyId();
        String startRefresh = Objects.requireNonNull(start.issued().refreshToken());

        HeldTransaction.Met<TokenOutcome, RevokeOutcome> met = OAuthFlows.holdFamily(ctx, familyId).commitBeforeBoth(
                () -> OAuthFlows.refresh(ctx, clientId, startRefresh, null), () -> revoke(ctx, clientId, startRefresh));

        TokenOutcome refreshed = met.first();
        assertThat(refreshed).isInstanceOf(TokenOutcome.Issued.class);
        assertThat(met.second()).isEqualTo(new RevokeOutcome.Succeeded());
        OAuthTokenFamily family = ctx.bean(OAuthTokenRepository.class).findFamily(familyId).orElseThrow();
        assertThat(family.revocationReason()).isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
        TokenOutcome.Issued issued = (TokenOutcome.Issued) refreshed;
        assertThat(accepted(ctx, issued.accessToken())).isFalse();
        assertThat(OAuthFlows.refresh(ctx, clientId, Objects.requireNonNull(issued.refreshToken()), null))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(ctx.bean(OAuthTokenRepository.class).findFamily(familyId).orElseThrow().revocationReason())
                .as("a refused refresh of a revoked family changes nothing").isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8415")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("OCV-05: a pruning that waits behind the revocation of every family of a client neither deadlocks nor removes them: the families the revocation revoked are kept for their retention")
    void pruneBehindClientRevocationKeepsTheRevokedFamilies(LedgerAppContext ctx) throws Exception {
        String clientId = OAuthFlows.publicClient(ctx, REDIRECT);
        OAuthTokenRepository families = ctx.bean(OAuthTokenRepository.class);
        OAuthFlows.ExpiredFamilies expired = OAuthFlows.ExpiredFamilies.insert(ctx, clientId);

        // the revocation revokes the low family and waits for the middle one; the pruning then waits for the low one
        HeldTransaction.Met<Integer, OAuthTokenRepository.PruneResult> met = OAuthFlows.holdFamily(ctx, expired.middle())
                .commitBeforeBoth(
                        () -> OAuthFlows.withIndexPlans(ctx, () -> ctx.bean(OAuthAdminService.class)
                                .revokeClient(clientId, OAuthFlows.OWNER)),
                        () -> OAuthFlows.withIndexPlans(ctx, () -> families.pruneExpiredAndRevoked(expired.cutoff(), 200)));

        assertThat(met.first()).isEqualTo(3);
        assertThat(met.second().deletedFamilies()).as("revoked after the cutoff: kept for the retention").isZero();
        for (String id : expired.ids()) {
            assertThat(families.findFamily(id)).as(id).hasValueSatisfying(family -> assertThat(
                    family.revocationReason()).isEqualTo(OAuthRevocationReason.CLIENT_REVOKED));
        }
    }
}
