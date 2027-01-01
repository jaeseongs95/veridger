// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAP-06: an authorization code that was already exchanged is refused to everyone, and its token family is revoked
 * ({@code CODE_REPLAY}) only when the client the code was issued to replays it with the PKCE verifier bound to it. A
 * replay by another client, or without that verifier, leaves the session of the client untouched.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthCodeReplayTest {

    private static final String REDIRECT = "https://client.example.test/cb";
    private static final String OTHER_VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-other-verifier";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8403")
    @Test
    @DisplayName("OAP-06: a replay of a used code by another client or without the verifier is refused and revokes nothing; the client's own replay with the verifier revokes the family")
    void replayRevokesOnlyForTheAuthenticatedOwnerOfTheCode(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        OAuthTokenService tokenService = ctx.bean(OAuthTokenService.class);
        OAuthTokenRepository families = ctx.bean(OAuthTokenRepository.class);
        String owner = OAuthFlows.publicClient(ctx, REDIRECT);
        String other = OAuthFlows.publicClient(ctx, REDIRECT);
        String code = OAuthFlows.approvedCode(ctx, OAuthFlows.query(owner, REDIRECT, null));
        TokenOutcome.Issued issued = (TokenOutcome.Issued) OAuthFlows.exchange(ctx, owner, code, REDIRECT,
                OAuthFlows.VERIFIER, null);
        AuthenticatedOAuthCaller caller = tokenService.authenticateAccessToken(issued.accessToken(),
                OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI).orElseThrow();

        TokenOutcome.Rejected refused = new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        assertThat(OAuthFlows.exchange(ctx, other, code, REDIRECT, OAuthFlows.VERIFIER, null))
                .as("another client with the right verifier").isEqualTo(refused);
        assertThat(OAuthFlows.exchange(ctx, other, code, REDIRECT, OTHER_VERIFIER, null))
                .as("another client with another verifier").isEqualTo(refused);
        assertThat(OAuthFlows.exchange(ctx, owner, code, REDIRECT, OTHER_VERIFIER, null))
                .as("the client without its verifier").isEqualTo(refused);
        OAuthTokenFamily untouched = families.findFamily(caller.familyId()).orElseThrow();
        assertThat(untouched.revokedAt()).isNull();
        assertThat(tokenService.authenticateAccessToken(issued.accessToken(), OAuthFlows.ISSUER,
                OAuthFlows.RESOURCE_URI)).isPresent();
        assertThat(OAuthFlows.refresh(ctx, owner, Objects.requireNonNull(issued.refreshToken()), null))
                .isInstanceOf(TokenOutcome.Issued.class);

        assertThat(OAuthFlows.exchange(ctx, owner, code, REDIRECT, OAuthFlows.VERIFIER, null))
                .as("the client's own replay with its verifier").isEqualTo(refused);
        OAuthTokenFamily revoked = families.findFamily(caller.familyId()).orElseThrow();
        assertThat(revoked.revokedAt()).isNotNull();
        assertThat(revoked.revocationReason()).isEqualTo(OAuthRevocationReason.CODE_REPLAY);
        assertThat(tokenService.authenticateAccessToken(issued.accessToken(), OAuthFlows.ISSUER,
                OAuthFlows.RESOURCE_URI)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8404")
    @Test
    @DisplayName("OAP-06: a first exchange by another client, or with a wrong verifier, is refused and leaves the code usable by its client")
    void refusedFirstExchangeLeavesTheCode(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        String owner = OAuthFlows.publicClient(ctx, REDIRECT);
        String other = OAuthFlows.publicClient(ctx, REDIRECT);
        String code = OAuthFlows.approvedCode(ctx, OAuthFlows.query(owner, REDIRECT, null));
        TokenOutcome.Rejected refused = new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        assertThat(OAuthFlows.exchange(ctx, other, code, REDIRECT, OAuthFlows.VERIFIER, null)).isEqualTo(refused);
        assertThat(OAuthFlows.exchange(ctx, owner, code, REDIRECT, OTHER_VERIFIER, null)).isEqualTo(refused);
        assertThat(OAuthFlows.exchange(ctx, owner, code, "https://client.example.test/other", OAuthFlows.VERIFIER,
                null)).isEqualTo(refused);
        assertThat(OAuthFlows.exchange(ctx, owner, code, REDIRECT, OAuthFlows.VERIFIER, null))
                .isInstanceOf(TokenOutcome.Issued.class);
    }
}
