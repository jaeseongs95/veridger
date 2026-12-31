// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.security.NoStoredCsrfTokens;
import org.veridger.mcp.security.PublicRequestSizeFilter;
import org.veridger.mcp.security.TransportOriginAuthorization;

/**
 * {@code @Order(2)} stateless security chain for public OAuth 2.1 discovery, JWKS, dynamic client registration, token
 * exchange, and revocation endpoints.
 *
 * <p>The browser rules are the ones of {@code /mcp}, with the same setting ({@code ledger.mcp.allowed-origins}): a request
 * that carries an Origin header is allowed only from a configured origin, and cross-origin access (CORS) is granted to
 * those origins only. With no configured origin there is no CORS at all, so no page of another origin can read an answer
 * or send a preflighted request, and a request that carries any Origin is refused. The CSRF protection of the POST
 * endpoints stays on and is bound to the same origin check ({@link OAuthEndpointCsrf}): these endpoints authenticate no
 * request by a cookie or a session.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnOAuth
public class OAuthEndpointsSecurityConfiguration {

    private static final String WELL_KNOWN_RESOURCE = "/.well-known/oauth-protected-resource";
    private static final String WELL_KNOWN_RESOURCE_SUB = "/.well-known/oauth-protected-resource/**";
    private static final String WELL_KNOWN_AUTH_SERVER = "/.well-known/oauth-authorization-server";
    private static final String WELL_KNOWN_JWKS = "/.well-known/jwks.json";
    private static final String REGISTER_PATH = "/oauth/register";
    private static final String TOKEN_PATH = "/oauth/token";
    private static final String REVOKE_PATH = "/oauth/revoke";

    @Bean
    @Order(2)
    SecurityFilterChain oauthEndpointsSecurity(HttpSecurity http, LedgerMcpProperties properties,
            TransportOriginAuthorization origin, NoStoredCsrfTokens csrfTokens, OAuthEndpointPolicy policy,
            PublicRequestSizeFilter size,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        return http
                .securityMatcher(WELL_KNOWN_RESOURCE, WELL_KNOWN_RESOURCE_SUB, WELL_KNOWN_AUTH_SERVER, WELL_KNOWN_JWKS,
                        REGISTER_PATH, TOKEN_PATH, REVOKE_PATH)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .cors(cors -> cors.configurationSource(corsConfigurationSource(properties.allowedOrigins())))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokens)
                        .csrfTokenRequestHandler(OAuthEndpointCsrf.handler(origin::allows)))
                .addFilterAfter(new OAuthRequestGate(policy, origin, size, errors, properties.oauth().dcrEnabled()),
                        CsrfFilter.class)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, WELL_KNOWN_RESOURCE, WELL_KNOWN_RESOURCE_SUB,
                                WELL_KNOWN_AUTH_SERVER, WELL_KNOWN_JWKS).access(origin)
                        .requestMatchers(HttpMethod.POST, REGISTER_PATH, TOKEN_PATH, REVOKE_PATH).access(origin)
                        .anyRequest().denyAll())
                .build();
    }

    /**
     * The CORS configuration of the chain: none when no origin is configured (a preflight then gets no CORS header and
     * the browser refuses the request), otherwise the configured origins with the methods and headers of the endpoints and
     * without credentials.
     */
    static CorsConfigurationSource corsConfigurationSource(List<String> allowedOrigins) {
        if (allowedOrigins.isEmpty()) {
            return ignored -> null;
        }
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.copyOf(allowedOrigins));
        config.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "MCP-Protocol-Version"));
        config.setAllowCredentials(false);
        return ignored -> config;
    }
}
