// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.ci;

import jakarta.servlet.http.HttpServletRequest;
import java.util.function.Predicate;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.veridger.mcp.security.NoStoredCsrfTokens;
import org.veridger.mcp.security.TransportOriginAuthorization;

/**
 * {@code @Order(3)} stateless security chain for the CI HTTP API ({@code /api/ci/**}).
 * Authenticates exclusively by Bearer token (no cookies, no HTTP session), enforces the server Host allowlist via the
 * global firewall, and binds stateless CSRF checks to {@link TransportOriginAuthorization}.
 */
@Configuration(proxyBeanMethods = false)
@NullMarked
public class CiApiSecurityConfiguration {

    public static final String OIDC_EXCHANGE_PATH = "/api/ci/oidc/exchange";
    public static final String TESTS_INGEST_PATH = "/api/ci/tests/ingest";
    public static final String TESTS_RESULTS_PATH = "/api/ci/tests/results";
    public static final String TESTS_SYNC_PATH = "/api/ci/tests/sync";

    @Bean
    @Order(3)
    SecurityFilterChain ciApiSecurity(HttpSecurity http, TransportOriginAuthorization origin,
            NoStoredCsrfTokens csrfTokens) {
        return http
                .securityMatcher("/api/ci/**")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokens)
                        .csrfTokenRequestHandler(originBoundCsrf(origin::allows)))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.POST, OIDC_EXCHANGE_PATH, TESTS_INGEST_PATH, TESTS_RESULTS_PATH,
                                TESTS_SYNC_PATH)
                        .access(origin)
                        .anyRequest().denyAll())
                .build();
    }

    private static CsrfTokenRequestHandler originBoundCsrf(Predicate<HttpServletRequest> allowedOrigin) {
        return new CsrfTokenRequestAttributeHandler() {
            @Override
            public @Nullable String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken csrfToken) {
                return allowedOrigin.test(request) ? csrfToken.getToken() : null;
            }
        };
    }
}
