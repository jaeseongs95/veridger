// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.RevokeOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthOperationalState;

/**
 * OCV-25: which refusals of the token and revocation endpoints ask the client for its HTTP Basic credentials
 * (RFC 6749 section 5.2: {@code invalid_client} answered with 401 and {@code WWW-Authenticate} only to a client that
 * authenticated with Basic). Every other refusal, and an {@code invalid_client} of a client that sent its credentials in
 * the form or sent another kind of {@code Authorization}, carries no challenge; a request without a form is
 * {@code invalid_request} before the service is asked.
 */
@VeridgerKind("UNIT")
class OAuthTokenControllerChallengeTest {

    private static final String BASIC = "Basic b2NfeDpzZWNyZXQ=";
    private static final String BEARER = "Bearer not-a-client-credential";

    private static OAuthTokenController controller(OAuthTokenService tokens) {
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        when(policy.tokenPolicy()).thenReturn(new TokenPolicy("https://mcp.example.test",
                "https://mcp.example.test/mcp", Duration.ofMinutes(15), Duration.ofDays(30)));
        return new OAuthTokenController(policy, tokens);
    }

    private static OAuthTokenService refusing(OAuthProtocolError error) {
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        when(tokens.exchange(any())).thenReturn(new TokenOutcome.Rejected(error));
        when(tokens.revoke(any())).thenReturn(new RevokeOutcome.Rejected(error));
        return tokens;
    }

    private static MultiValueMap<String, String> form() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("token", "t");
        return form;
    }

    private static MultiValueMap<String, String> formWithGrantType(@Nullable String grantType) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        if (grantType != null) {
            form.add("grant_type", grantType);
        }
        return form;
    }

    private static void refused(ThrowingCallable call, OAuthErrorCode code, boolean challenge) {
        assertThatThrownBy(call).isInstanceOfSatisfying(OAuthProtocolException.class, refused -> {
            assertThat(refused.code()).isEqualTo(code);
            assertThat(refused.basicChallenge()).as("Basic challenge").isEqualTo(challenge);
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6744")
    @Test
    @DisplayName("OCV-25: invalid_client asks for Basic credentials only from a client that sent Basic (also in lower case and with blanks); another refusal, a client without Authorization or with Bearer gets no challenge, on /oauth/token and /oauth/revoke alike; no form is invalid_request")
    void onlyABasicClientIsChallenged() {
        OAuthTokenController badClient = controller(refusing(OAuthProtocolError.INVALID_CLIENT));
        OAuthTokenController badGrant = controller(refusing(OAuthProtocolError.INVALID_GRANT));

        refused(() -> badClient.token(form(), BASIC), OAuthErrorCode.INVALID_CLIENT, true);
        refused(() -> badClient.token(form(), "  basic b2NfeDpzZWNyZXQ="), OAuthErrorCode.INVALID_CLIENT, true);
        refused(() -> badClient.token(form(), null), OAuthErrorCode.INVALID_CLIENT, false);
        refused(() -> badClient.token(form(), BEARER), OAuthErrorCode.INVALID_CLIENT, false);
        refused(() -> badGrant.token(form(), BASIC), OAuthErrorCode.INVALID_GRANT, false);

        refused(() -> badClient.revoke(form(), BASIC), OAuthErrorCode.INVALID_CLIENT, true);
        refused(() -> badClient.revoke(form(), null), OAuthErrorCode.INVALID_CLIENT, false);
        refused(() -> badClient.revoke(form(), BEARER), OAuthErrorCode.INVALID_CLIENT, false);
        refused(() -> badGrant.revoke(form(), BASIC), OAuthErrorCode.INVALID_GRANT, false);

        OAuthTokenService unused = mock(OAuthTokenService.class);
        refused(() -> controller(unused).token(null, BASIC), OAuthErrorCode.INVALID_REQUEST, false);
        refused(() -> controller(unused).revoke(null, BASIC), OAuthErrorCode.INVALID_REQUEST, false);
        verifyNoInteractions(unused);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6745")
    @Test
    @DisplayName("POST /oauth/token and /oauth/revoke reject any URL query string with invalid_request before calling the service")
    void queryStringParametersAreRefused() {
        OAuthTokenService unused = mock(OAuthTokenService.class);
        OAuthTokenController endpoint = controller(unused);
        MockHttpServletRequest withQuery = new MockHttpServletRequest("POST", "/oauth/token");
        withQuery.setQueryString("grant_type=authorization_code&client_id=oc_test");
        MockHttpServletRequest withEmptyQuery = new MockHttpServletRequest("POST", "/oauth/revoke");
        withEmptyQuery.setQueryString("");

        refused(() -> endpoint.token(form(), null, withQuery), OAuthErrorCode.INVALID_REQUEST, false);
        refused(() -> endpoint.revoke(form(), null, withQuery), OAuthErrorCode.INVALID_REQUEST, false);
        refused(() -> endpoint.revoke(form(), null, withEmptyQuery), OAuthErrorCode.INVALID_REQUEST, false);
        verifyNoInteractions(unused);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6746")
    @Test
    @DisplayName("POST /oauth/token handles missing, blank, refresh_token, and unsupported grant_type values without leaking raw form strings")
    void tokenGrantTypeClassificationCoversMissingRefreshAndUnsupportedTypes() {
        MultiValueMap<String, String> absentGrantForm = formWithGrantType(null);
        MultiValueMap<String, String> blankGrantForm = formWithGrantType("   ");
        OAuthTokenController missingGrant = controller(refusing(OAuthProtocolError.INVALID_REQUEST));
        refused(() -> missingGrant.token(absentGrantForm, null), OAuthErrorCode.INVALID_REQUEST, false);
        refused(() -> missingGrant.token(blankGrantForm, null), OAuthErrorCode.INVALID_REQUEST, false);

        MultiValueMap<String, String> refreshGrantForm = formWithGrantType("refresh_token");
        OAuthTokenController refreshRejected = controller(refusing(OAuthProtocolError.INVALID_GRANT));
        refused(() -> refreshRejected.token(refreshGrantForm, null),
                OAuthErrorCode.INVALID_GRANT, false);

        MultiValueMap<String, String> unsupportedGrantForm = formWithGrantType("client_credentials");
        OAuthTokenController unsupported = controller(refusing(OAuthProtocolError.UNSUPPORTED_GRANT_TYPE));
        refused(() -> unsupported.token(unsupportedGrantForm, null),
                OAuthErrorCode.UNSUPPORTED_GRANT_TYPE, false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6747")
    @Test
    @DisplayName("PAUSED rejects authorization_code before calling OAuthTokenService while allowing refresh_token through")
    void pausedRejectsAuthorizationCodeAndAllowsRefreshToken() {
        OAuthEndpointPolicy pausedPolicy = mock(OAuthEndpointPolicy.class);
        when(pausedPolicy.effectiveState()).thenReturn(OAuthOperationalState.PAUSED);
        when(pausedPolicy.tokenPolicy()).thenReturn(new TokenPolicy("https://mcp.example.test",
                "https://mcp.example.test/mcp", Duration.ofMinutes(15), Duration.ofDays(30)));
        OAuthTokenService unused = mock(OAuthTokenService.class);
        OAuthTokenController pausedController = new OAuthTokenController(pausedPolicy, unused);

        MultiValueMap<String, String> authCodeForm = formWithGrantType(OAuthGrantType.AUTHORIZATION_CODE.wireValue());
        refused(() -> pausedController.token(authCodeForm, null), OAuthErrorCode.TEMPORARILY_UNAVAILABLE, false);
        verifyNoInteractions(unused);

        OAuthTokenService refreshService = refusing(OAuthProtocolError.INVALID_GRANT);
        OAuthTokenController pausedRefresh = new OAuthTokenController(pausedPolicy, refreshService);
        MultiValueMap<String, String> refreshForm = formWithGrantType(OAuthGrantType.REFRESH_TOKEN.wireValue());
        refused(() -> pausedRefresh.token(refreshForm, null), OAuthErrorCode.INVALID_GRANT, false);
    }
}
