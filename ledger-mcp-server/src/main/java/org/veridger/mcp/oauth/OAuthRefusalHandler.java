// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.value.VisibleText;

/**
 * Every refusal of the token and revocation filters, answered and logged by the error advice of the server: the body
 * holds the error code alone, never the description that the framework adds.
 */
@NullMarked
@RequiredArgsConstructor
final class OAuthRefusalHandler implements AuthenticationFailureHandler {

    private final HandlerExceptionResolver errors;

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException exception) {
        String wireValue = ((OAuth2AuthenticationException) exception).getError().getErrorCode();
        OAuthErrorCode code = Arrays.stream(OAuthErrorCode.values())
                .filter(known -> known.wireValue().equals(wireValue))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Unknown OAuth error " + wireValue));
        // RFC 6749 section 5.2: a client that tried the Authorization header is answered with a challenge
        boolean challenge = code == OAuthErrorCode.INVALID_CLIENT
                && StringUtils.hasText(request.getHeader(HttpHeaders.AUTHORIZATION));
        errors.resolveException(request, response, null, OAuthRequestGate.REVOKE.matches(request)
                ? OAuthProtocolException.revokeRefused(code, challenge)
                : OAuthProtocolException.tokenRefused(code, challenge,
                        knownGrantType(request.getParameter("grant_type"))));
    }

    private static String knownGrantType(@Nullable String grantType) {
        if (!VisibleText.hasVisibleGlyph(grantType)) {
            return "missing";
        }
        return OAuthGrantType.fromWireValue(grantType)
                .map(OAuthGrantType::wireValue)
                .orElse("other");
    }
}
