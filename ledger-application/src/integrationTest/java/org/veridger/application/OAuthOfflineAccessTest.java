// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAP-04: a refresh token is issued only when the granted scopes hold {@code offline_access}: at the code exchange, and
 * at a refresh that keeps it. A request without it gets an access token alone; the scope of the response says what was
 * granted.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthOfflineAccessTest {

    private static final String REDIRECT = "https://client.example.test/cb";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8443")
    @Test
    @DisplayName("OAP-04: an authorization for mcp:tools alone issues no refresh token")
    void withoutOfflineAccessNoRefreshToken(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.Approved approved = OAuthFlows.approved(ctx, keys, REDIRECT, "mcp:tools");
        TokenOutcome.Issued issued = (TokenOutcome.Issued) approved.exchange(ctx, null);
        assertThat(issued.scope()).isEqualTo("mcp:tools");
        assertThat(issued.refreshToken()).isNull();
        assertThat(issued.accessToken()).isNotBlank();
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM oauth_refresh_token t JOIN oauth_token_family f "
                + "ON f.family_id = t.family_id WHERE f.client_id = ?").param(approved.clientId()).query(Long.class).single())
                .isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8444")
    @Test
    @DisplayName("OAP-04: a code exchange that narrows the scope to mcp:tools issues no refresh token")
    void narrowedAtTheExchangeNoRefreshToken(LedgerAppContext ctx, @TempDir Path keys) {
        TokenOutcome.Issued issued = (TokenOutcome.Issued) OAuthFlows
                .approved(ctx, keys, REDIRECT, "mcp:tools offline_access").exchange(ctx, "mcp:tools");
        assertThat(issued.scope()).isEqualTo("mcp:tools");
        assertThat(issued.refreshToken()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8445")
    @Test
    @DisplayName("OAP-04: with offline_access the exchange and every refresh that keeps it rotate a refresh token; a refresh that narrows it away rotates the presented one and issues none")
    void withOfflineAccessRefreshTokensRotate(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.Connection connection = OAuthFlows.connected(ctx, keys, REDIRECT);
        String clientId = connection.clientId();
        TokenOutcome.Issued first = connection.issued();
        assertThat(first.scope()).isEqualTo("mcp:tools offline_access");
        assertThat(first.refreshToken()).isNotBlank();

        TokenOutcome.Issued kept = (TokenOutcome.Issued) OAuthFlows.refresh(ctx, clientId, first.refreshToken(), null);
        assertThat(kept.scope()).isEqualTo("mcp:tools offline_access");
        assertThat(kept.refreshToken()).isNotBlank().isNotEqualTo(first.refreshToken());

        TokenOutcome.Issued narrowed = (TokenOutcome.Issued) OAuthFlows.refresh(ctx, clientId, kept.refreshToken(),
                "mcp:tools");
        assertThat(narrowed.scope()).isEqualTo("mcp:tools");
        assertThat(narrowed.refreshToken()).isNull();
        assertThat(ctx.bean(OAuthTokenService.class).authenticateAccessToken(narrowed.accessToken(), OAuthFlows.ISSUER,
                OAuthFlows.RESOURCE_URI)).isPresent();
        assertThat(OAuthFlows.refresh(ctx, clientId, kept.refreshToken(), null))
                .as("the presented refresh token was rotated by the narrowing refresh")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
    }
}
