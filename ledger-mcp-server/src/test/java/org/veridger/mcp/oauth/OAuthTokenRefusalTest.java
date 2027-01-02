// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.RevokeOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthOperationalState;

/**
 * OCV-25: which refusals of the token and revocation endpoints ask the client for its HTTP Basic credentials
 * (RFC 6749 section 5.2: {@code invalid_client} answered with 401 and {@code WWW-Authenticate} to a client that tried
 * the {@code Authorization} header). Every other refusal, and an {@code invalid_client} of a client that sent its
 * credentials in the form, carries no challenge; a request without a form is {@code invalid_request} before the service
 * is asked.
 */
@VeridgerKind("UNIT")
class OAuthTokenRefusalTest {

    private static final String BASIC = "Basic b2NfeDpzZWNyZXQ=";
    private static final String BEARER = "Bearer not-a-client-credential";
    private static final String TOKEN = "/oauth/token";
    private static final String REVOKE = "/oauth/revoke";

    private static OAuthTokenService refusing(OAuthProtocolError error) {
        OAuthTokenService tokens = OAuthEndpoints.knowingEveryClient();
        when(tokens.exchange(any())).thenReturn(new TokenOutcome.Rejected(error));
        when(tokens.revoke(any())).thenReturn(new RevokeOutcome.Rejected(error));
        return tokens;
    }

    private static Map<String, String> form() {
        return Map.of("grant_type", "authorization_code", "token", "t");
    }

    private static Map<String, String> formWithGrantType(@Nullable String grantType) {
        Map<String, String> form = new LinkedHashMap<>();
        // a form of another parameter, so that the request has a body without a grant type
        form.put("client_id", "oc_x");
        if (grantType != null) {
            form.put("grant_type", grantType);
        }
        return form;
    }

    private static void refused(MockHttpServletResponse answer, OAuthErrorCode code, boolean challenge)
            throws Exception {
        assertThat(answer.getContentAsString()).isEqualTo("{\"error\":\"" + code.wireValue() + "\"}");
        assertThat(answer.getStatus()).isEqualTo(switch (code) {
            case INVALID_CLIENT -> 401;
            case TEMPORARILY_UNAVAILABLE -> 503;
            default -> 400;
        });
        assertThat(answer.getHeader(HttpHeaders.WWW_AUTHENTICATE)).as("Basic challenge")
                .isEqualTo(challenge ? "Basic realm=\"veridger-oauth\"" : null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6744")
    @Test
    @DisplayName("OCV-25: invalid_client asks for Basic credentials from a client that sent an Authorization "
            + "header of any scheme; another refusal and a client without the header get no challenge, on "
            + "/oauth/token and /oauth/revoke alike; no form is invalid_request")
    void onlyABasicClientIsChallenged() throws Exception {
        try (OAuthEndpoints badClient = OAuthEndpoints.of(OAuthEndpoints.policy(),
                refusing(OAuthProtocolError.INVALID_CLIENT));
                OAuthEndpoints badGrant = OAuthEndpoints.of(OAuthEndpoints.policy(),
                        refusing(OAuthProtocolError.INVALID_GRANT))) {
            refused(badClient.post(TOKEN, form(), BASIC), OAuthErrorCode.INVALID_CLIENT, true);
            refused(badClient.post(TOKEN, form(), "  basic b2NfeDpzZWNyZXQ="), OAuthErrorCode.INVALID_CLIENT, true);
            refused(badClient.post(TOKEN, form(), null), OAuthErrorCode.INVALID_CLIENT, false);
            refused(badClient.post(TOKEN, form(), BEARER), OAuthErrorCode.INVALID_CLIENT, true);
            refused(badGrant.post(TOKEN, form(), BASIC), OAuthErrorCode.INVALID_GRANT, false);

            refused(badClient.post(REVOKE, form(), BASIC), OAuthErrorCode.INVALID_CLIENT, true);
            refused(badClient.post(REVOKE, form(), null), OAuthErrorCode.INVALID_CLIENT, false);
            refused(badClient.post(REVOKE, form(), BEARER), OAuthErrorCode.INVALID_CLIENT, true);
            refused(badGrant.post(REVOKE, form(), BASIC), OAuthErrorCode.INVALID_GRANT, false);
        }

        OAuthTokenService unused = mock(OAuthTokenService.class);
        try (OAuthEndpoints endpoints = OAuthEndpoints.of(OAuthEndpoints.policy(), unused)) {
            refused(endpoints.post(TOKEN, Map.of(), BASIC), OAuthErrorCode.INVALID_REQUEST, false);
            refused(endpoints.post(REVOKE, Map.of(), BASIC), OAuthErrorCode.INVALID_REQUEST, false);
        }
        verifyNoInteractions(unused);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEWC06")
    @Test
    @DisplayName("the Basic challenge is the same when the credentials stand in a later Authorization line")
    void everyAuthorizationLineIsRead() throws Exception {
        try (OAuthEndpoints badClient = OAuthEndpoints.of(OAuthEndpoints.policy(),
                refusing(OAuthProtocolError.INVALID_CLIENT))) {
            for (String path : List.of(TOKEN, REVOKE)) {
                refused(badClient.perform(OAuthEndpoints.form(path, form(), "").header(HttpHeaders.AUTHORIZATION, BASIC)),
                        OAuthErrorCode.INVALID_CLIENT, true);
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6745")
    @Test
    @DisplayName("POST /oauth/token and /oauth/revoke reject any URL query string with invalid_request before "
            + "calling the service")
    void queryStringParametersAreRefused() throws Exception {
        OAuthTokenService unused = mock(OAuthTokenService.class);
        try (OAuthEndpoints endpoints = OAuthEndpoints.of(OAuthEndpoints.policy(), unused)) {
            String query = "grant_type=authorization_code&client_id=oc_test";

            refused(endpoints.perform(OAuthEndpoints.form(TOKEN, form(), null).with(queryString(query))),
                    OAuthErrorCode.INVALID_REQUEST, false);
            refused(endpoints.perform(OAuthEndpoints.form(REVOKE, form(), null).with(queryString(query))),
                    OAuthErrorCode.INVALID_REQUEST, false);
            refused(endpoints.perform(OAuthEndpoints.form(REVOKE, form(), null).with(queryString(""))),
                    OAuthErrorCode.INVALID_REQUEST, false);
        }
        verifyNoInteractions(unused);
    }

    private static RequestPostProcessor queryString(String query) {
        return request -> {
            request.setQueryString(query);
            return request;
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6746")
    @Test
    @DisplayName("POST /oauth/token handles missing, blank, refresh_token, and unsupported grant_type values "
            + "without leaking raw form strings")
    void tokenGrantTypeClassificationCoversMissingRefreshAndUnsupportedTypes() throws Exception {
        try (OAuthEndpoints missingGrant = OAuthEndpoints.of(OAuthEndpoints.policy(),
                refusing(OAuthProtocolError.INVALID_REQUEST))) {
            refused(missingGrant.post(TOKEN, formWithGrantType(null), null), OAuthErrorCode.INVALID_REQUEST, false);
            refused(missingGrant.post(TOKEN, formWithGrantType("   "), null), OAuthErrorCode.INVALID_REQUEST, false);
        }
        try (OAuthEndpoints refreshRejected = OAuthEndpoints.of(OAuthEndpoints.policy(),
                refusing(OAuthProtocolError.INVALID_GRANT))) {
            refused(refreshRejected.post(TOKEN, formWithGrantType("refresh_token"), null),
                    OAuthErrorCode.INVALID_GRANT, false);
        }
        try (OAuthEndpoints unsupported = OAuthEndpoints.of(OAuthEndpoints.policy(),
                refusing(OAuthProtocolError.UNSUPPORTED_GRANT_TYPE))) {
            refused(unsupported.post(TOKEN, formWithGrantType("client_credentials"), null),
                    OAuthErrorCode.UNSUPPORTED_GRANT_TYPE, false);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6747")
    @Test
    @DisplayName("PAUSED rejects authorization_code before calling OAuthTokenService while allowing "
            + "refresh_token through")
    void pausedRejectsAuthorizationCodeAndAllowsRefreshToken() throws Exception {
        OAuthEndpointPolicy pausedPolicy = OAuthEndpoints.policy();
        when(pausedPolicy.effectiveState()).thenReturn(OAuthOperationalState.PAUSED);
        OAuthTokenService unused = mock(OAuthTokenService.class);
        try (OAuthEndpoints paused = OAuthEndpoints.of(pausedPolicy, unused)) {
            refused(paused.post(TOKEN, formWithGrantType(OAuthGrantType.AUTHORIZATION_CODE.wireValue()), null),
                    OAuthErrorCode.TEMPORARILY_UNAVAILABLE, false);
        }
        verifyNoInteractions(unused);

        try (OAuthEndpoints pausedRefresh = OAuthEndpoints.of(pausedPolicy,
                refusing(OAuthProtocolError.INVALID_GRANT))) {
            refused(pausedRefresh.post(TOKEN, formWithGrantType(OAuthGrantType.REFRESH_TOKEN.wireValue()), null),
                    OAuthErrorCode.INVALID_GRANT, false);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8795")
    @Test
    @DisplayName("A failure of the database behind the token endpoint is the server error of the error advice, "
            + "not an OAuth refusal")
    void aDatabaseFailureIsNoRefusal() throws Exception {
        OAuthTokenService broken = OAuthEndpoints.knowingEveryClient();
        when(broken.exchange(any())).thenThrow(new DataAccessResourceFailureException("no connection"));

        try (OAuthEndpoints endpoints = OAuthEndpoints.of(OAuthEndpoints.policy(), broken)) {
            MockHttpServletResponse answer = endpoints.post(TOKEN, form(), null);

            assertThat(answer.getStatus()).isEqualTo(500);
            assertThat(answer.getContentAsString()).contains("INTERNAL_ERROR").doesNotContain("no connection");
        }
    }
}
