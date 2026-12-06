// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.CorsConfiguration;
import org.veridger.mcp.config.LedgerMcpProperties;

/**
 * {@code @Order(2)} stateless security chain for public OAuth 2.1 discovery, JWKS, dynamic client registration, token
 * exchange, and revocation endpoints.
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
    SecurityFilterChain oauthEndpointsSecurity(HttpSecurity http, LedgerMcpProperties properties) throws Exception {
        CorsConfiguration corsConfig = buildCorsConfiguration(properties);
        return http
                .securityMatcher(WELL_KNOWN_RESOURCE, WELL_KNOWN_RESOURCE_SUB, WELL_KNOWN_AUTH_SERVER, WELL_KNOWN_JWKS,
                        REGISTER_PATH, TOKEN_PATH, REVOKE_PATH)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .cors(cors -> cors.configurationSource(request -> corsConfig))
                // Public RFC 7591 / RFC 6749 / RFC 7009 endpoints carry zero cookie or browser-session credentials;
                // client authentication relies solely on PKCE S256 verifiers and explicit client credentials.
                .csrf(csrf -> csrf.ignoringRequestMatchers(REGISTER_PATH, TOKEN_PATH, REVOKE_PATH))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(HttpMethod.GET, WELL_KNOWN_RESOURCE, WELL_KNOWN_RESOURCE_SUB,
                                WELL_KNOWN_AUTH_SERVER, WELL_KNOWN_JWKS).permitAll()
                        .requestMatchers(HttpMethod.POST, REGISTER_PATH, TOKEN_PATH, REVOKE_PATH).permitAll()
                        .anyRequest().denyAll())
                .build();
    }

    private static CorsConfiguration buildCorsConfiguration(LedgerMcpProperties properties) {
        CorsConfiguration config = new CorsConfiguration();
        if (properties.allowedOrigins().isEmpty()) {
            config.setAllowedOrigins(List.of("*"));
        } else {
            config.setAllowedOrigins(properties.allowedOrigins());
        }
        config.setAllowedMethods(List.of("GET", "POST", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "MCP-Protocol-Version"));
        config.setAllowCredentials(false);
        return config;
    }
}
