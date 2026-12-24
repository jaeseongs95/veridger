// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.refusal;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.domain.error.ValidationReason;

/**
 * OAP-02: a redirect URI of a loopback IP literal ({@code http://127.0.0.1}, {@code http://[::1]}) matches its
 * registration with any port (RFC 8252 section 7.3); everything else, {@code localhost} included, matches exactly.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthLoopbackRedirectTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8440")
    @ParameterizedTest
    @CsvSource({
        "http://127.0.0.1:43210/oauth/callback, http://127.0.0.1:50001/oauth/callback",
        "http://127.0.0.1/oauth/callback, http://127.0.0.1:50001/oauth/callback",
        "http://127.0.0.1:43210/oauth/callback, http://127.0.0.1/oauth/callback",
        "http://[::1]:43210/cb?app=1, http://[::1]:61000/cb?app=1",
        "HTTP://127.0.0.1:43210/cb, http://127.0.0.1:50001/cb"
    })
    @DisplayName("OAP-02: a loopback IP literal redirect matches its registration with any port")
    void loopbackIpLiteralMatchesAnyPort(String registered, String requested, LedgerAppContext ctx) {
        String clientId = OAuthFlows.publicClient(ctx, registered);
        assertThat(ctx.bean(OAuthConsentService.class).deny(OAuthFlows.query(clientId, requested, null)).locationUri())
                .startsWith(requested + (requested.contains("?") ? "&" : "?") + "error=access_denied");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9885")
    @ParameterizedTest
    @CsvSource({
        "http://127.0.0.1:43210/oauth/callback, http://127.0.0.1:50001/oauth/other, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "http://127.0.0.1:43210/oauth/callback, http://127.0.0.1:50001/oauth/callback/, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "http://127.0.0.1:43210/cb?app=1, http://127.0.0.1:50001/cb?app=2, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "http://127.0.0.1:43210/cb?app=1, http://127.0.0.1:50001/cb, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "http://127.0.0.1:43210/cb, http://[::1]:43210/cb, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "http://127.0.0.1:43210/cb, http://127.0.0.2:43210/cb, OAUTH_REDIRECT_URI_INVALID",
        "http://127.0.0.1:43210/cb, https://127.0.0.1:43210/cb, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "http://127.0.0.1:43210/cb, http://127.0.0.1:50001/cb#frag, OAUTH_REDIRECT_URI_INVALID",
        "http://127.0.0.1:43210/cb, http://user@127.0.0.1:50001/cb, OAUTH_REDIRECT_URI_INVALID",
        "http://localhost:43210/cb, http://localhost:50001/cb, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "http://localhost:43210/cb, http://127.0.0.1:43210/cb, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "https://client.example.test:8443/cb, https://client.example.test:9443/cb, OAUTH_REDIRECT_URI_NOT_REGISTERED",
        "https://client.example.test/cb, https://client.example.test:443/cb, OAUTH_REDIRECT_URI_NOT_REGISTERED"
    })
    @DisplayName("OAP-02: any other difference from the registration is refused")
    void otherDifferencesAreRefused(String registered, String requested, ValidationReason reason, LedgerAppContext ctx) {
        String clientId = OAuthFlows.publicClient(ctx, registered);
        assertThatThrownBy(() -> ctx.bean(OAuthConsentService.class).deny(OAuthFlows.query(clientId, requested, null)))
                .satisfies(refusal("redirect_uri", reason));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8441")
    @Test
    @DisplayName("OAP-02: an authorization request on another loopback port is accepted, its code is bound to the URI of the request, and a denial goes to that URI")
    void authorizationOnAnotherLoopbackPortCompletes(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        String registered = "http://127.0.0.1:43210/oauth/callback";
        String requested = "http://127.0.0.1:50001/oauth/callback";
        String clientId = OAuthFlows.publicClient(ctx, registered);
        OAuthConsentService consent = ctx.bean(OAuthConsentService.class);

        AuthorizeQuery query = OAuthFlows.query(clientId, requested, null);
        String code = OAuthFlows.approvedCode(ctx, query);

        TokenOutcome registeredUri = OAuthFlows.exchange(ctx, clientId, code, registered, OAuthFlows.VERIFIER, null);
        assertThat(registeredUri).as("the token request repeats the redirect URI of the authorization request")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(OAuthFlows.exchange(ctx, clientId, code, requested, OAuthFlows.VERIFIER, null))
                .isInstanceOf(TokenOutcome.Issued.class);

        assertThat(consent.deny(query).locationUri())
                .startsWith(requested + "?error=access_denied")
                .endsWith("&state=state-1");
        assertThatThrownBy(() -> consent.deny(OAuthFlows.query(clientId, "http://127.0.0.1:50001/elsewhere", null)))
                .satisfies(refusal("redirect_uri", ValidationReason.OAUTH_REDIRECT_URI_NOT_REGISTERED));
        assertThatThrownBy(() -> consent.deny(OAuthFlows.query(clientId, "http://localhost:50001/oauth/callback",
                null))).satisfies(refusal("redirect_uri", ValidationReason.OAUTH_REDIRECT_URI_NOT_REGISTERED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8442")
    @Test
    @DisplayName("OAP-02: a localhost registration keeps the exact match")
    void localhostKeepsTheExactMatch(LedgerAppContext ctx) {
        String clientId = OAuthFlows.publicClient(ctx, "http://localhost:43210/cb");
        OAuthConsentService consent = ctx.bean(OAuthConsentService.class);
        assertThat(consent.deny(OAuthFlows.query(clientId, "http://localhost:43210/cb", null)).locationUri())
                .startsWith("http://localhost:43210/cb?error=access_denied");
        assertThatThrownBy(() -> consent.deny(OAuthFlows.query(clientId, "http://localhost:50001/cb", null)))
                .satisfies(refusal("redirect_uri", ValidationReason.OAUTH_REDIRECT_URI_NOT_REGISTERED));
    }
}
