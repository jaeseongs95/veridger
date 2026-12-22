// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;

/**
 * OAP-04: a refresh token is issued only when the granted scopes hold {@code offline_access}: at the code exchange, and
 * at a refresh that keeps it. A request without it gets an access token alone; the scope of the response says what was
 * granted.
 */
@LedgerServiceTest
class OAuthOfflineAccessTest {

    private static final String REDIRECT = "https://client.example.test/cb";

    @Test
    @DisplayName("OAP-04: an authorization for mcp:tools alone issues no refresh token")
    void withoutOfflineAccessNoRefreshToken(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, "mcp:tools"));
        TokenOutcome.Issued issued = (TokenOutcome.Issued) OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null);
        assertThat(issued.scope()).isEqualTo("mcp:tools");
        assertThat(issued.refreshToken()).isNull();
        assertThat(issued.accessToken()).isNotBlank();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM oauth_refresh_token t JOIN oauth_token_family f "
                + "ON f.family_id = t.family_id WHERE f.client_id = ?").param(clientId).query(Long.class).single())
                .isZero();
    }

    @Test
    @DisplayName("OAP-04: a code exchange that narrows the scope to mcp:tools issues no refresh token")
    void narrowedAtTheExchangeNoRefreshToken(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, "mcp:tools offline_access"));
        TokenOutcome.Issued issued = (TokenOutcome.Issued) OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, "mcp:tools");
        assertThat(issued.scope()).isEqualTo("mcp:tools");
        assertThat(issued.refreshToken()).isNull();
    }

    @Test
    @DisplayName("OAP-04: with offline_access the exchange and every refresh that keeps it rotate a refresh token; a refresh that narrows it away rotates the presented one and issues none")
    void withOfflineAccessRefreshTokensRotate(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        TokenOutcome.Issued first = (TokenOutcome.Issued) OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null);
        assertThat(first.scope()).isEqualTo("mcp:tools offline_access");
        assertThat(first.refreshToken()).isNotBlank();

        TokenOutcome.Issued kept = (TokenOutcome.Issued) OAuthFlows.refresh(s, clientId, first.refreshToken(), null);
        assertThat(kept.scope()).isEqualTo("mcp:tools offline_access");
        assertThat(kept.refreshToken()).isNotBlank().isNotEqualTo(first.refreshToken());

        TokenOutcome.Issued narrowed = (TokenOutcome.Issued) OAuthFlows.refresh(s, clientId, kept.refreshToken(),
                "mcp:tools");
        assertThat(narrowed.scope()).isEqualTo("mcp:tools");
        assertThat(narrowed.refreshToken()).isNull();
        assertThat(s.bean(OAuthTokenService.class).authenticateAccessToken(narrowed.accessToken(), OAuthFlows.ISSUER,
                OAuthFlows.RESOURCE_URI)).isPresent();
        assertThat(OAuthFlows.refresh(s, clientId, kept.refreshToken(), null))
                .as("the presented refresh token was rotated by the narrowing refresh")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
    }
}
