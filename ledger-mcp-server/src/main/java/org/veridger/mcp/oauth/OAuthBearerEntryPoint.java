// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.NullMarked;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.veridger.domain.rule.OAuthOperationalState;

/**
 * Renders 401 Bearer challenges on {@code /mcp}. When OAuth 2.1 is enabled the challenge advertises the configured public
 * RFC 9728 {@code resource_metadata} URL (even behind a loopback-bound reverse proxy). When it is disabled the entry point
 * is Spring Security's own, untouched: its default {@code resource_metadata} (the origin of the request) is the challenge
 * that a server without OAuth has always sent, so a default installation answers exactly as before. When OAuth is enabled
 * but turned off at run time ({@code OFF}), the metadata answers 404, so the challenge names no {@code resource_metadata}.
 */
@Component
@NullMarked
public final class OAuthBearerEntryPoint implements AuthenticationEntryPoint {

    private static final Logger LOG = LoggerFactory.getLogger(OAuthBearerEntryPoint.class);

    private final BearerTokenAuthenticationEntryPoint delegate = new BearerTokenAuthenticationEntryPoint();
    private final BooleanSupplier turnedOff;

    public OAuthBearerEntryPoint(OAuthEndpointPolicy policy) {
        if (policy.enabled()) {
            String metadataUrl = policy.protectedResourceMetadataUrl();
            delegate.setResourceMetadataParameterResolver(ignored -> metadataUrl);
            turnedOff = () -> policy.effectiveState() == OAuthOperationalState.OFF;
        } else {
            turnedOff = () -> false;
        }
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
            AuthenticationException authException) {
        if (turnedOff.getAsBoolean()) {
            challengeWithoutMetadata(response, authException);
        } else {
            delegate.commence(request, response, authException);
        }
        LOG.info("mcp bearer challenge: status={} method={} reason={}",
                response.getStatus(), request.getMethod(), classifyReason(request, authException));
    }

    /**
     * The challenge of RFC 6750 section 3 with the parameters that Spring Security's entry point sets (the error, its
     * description, URI and scope, and the status of a bearer token error), but without {@code resource_metadata}.
     */
    private static void challengeWithoutMetadata(HttpServletResponse response, AuthenticationException authException) {
        HttpStatus status = HttpStatus.UNAUTHORIZED;
        Map<String, String> parameters = new LinkedHashMap<>();
        if (authException instanceof OAuth2AuthenticationException oauthException) {
            OAuth2Error error = oauthException.getError();
            parameters.put("error", error.getErrorCode());
            String description = error.getDescription();
            if (StringUtils.hasText(description)) {
                parameters.put("error_description", description);
            }
            String uri = error.getUri();
            if (StringUtils.hasText(uri)) {
                parameters.put("error_uri", uri);
            }
            if (error instanceof BearerTokenError bearerError) {
                String scope = bearerError.getScope();
                if (StringUtils.hasText(scope)) {
                    parameters.put("scope", scope);
                }
                status = bearerError.getHttpStatus();
            }
        }
        StringJoiner challenge = new StringJoiner(", ", "Bearer ", "");
        challenge.setEmptyValue("Bearer");
        parameters.forEach((name, value) -> challenge.add(name + "=\"" + value + "\""));
        response.addHeader(HttpHeaders.WWW_AUTHENTICATE, challenge.toString());
        response.setStatus(status.value());
    }

    private static String classifyReason(HttpServletRequest request, AuthenticationException authException) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authorization == null || authorization.isBlank()) {
            return "missing_bearer_token";
        }
        if (authException instanceof OAuth2AuthenticationException oauthException) {
            return oauthException.getError().getErrorCode();
        }
        return "authentication_failed";
    }
}
