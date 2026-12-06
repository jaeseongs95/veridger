// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import jakarta.servlet.DispatcherType;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.HttpStatusRequestRejectedHandler;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.oauth.McpBearerAuthenticationProvider;
import org.veridger.mcp.oauth.OAuthBearerEntryPoint;

/**
 * The transport security of the server, all of it Spring Security: the Host header must be on the allow list (the
 * firewall refuses any other with 403, before anything else runs: the guard against DNS rebinding), a request with
 * an Origin header must come from an allowed origin, and everything on {@code /mcp} needs either the static agent
 * bearer token or a verified OAuth 2.1 EdDSA access JWT (401 without or with a wrong one). The server keeps no HTTP
 * session of its own: no request, refused or served, makes one ({@link NoStoredCsrfTokens}).
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class McpSecurityConfiguration {

    /**
     * A {@code @Bean} method because the firewall is a Spring Security type that the framework picks up by type and that
     * is configured with the allowed hosts of this server; it has no constructor the container could fill.
     */
    @Bean
    HttpFirewall httpFirewall(LedgerMcpProperties properties) {
        Set<String> hosts = Set.copyOf(properties.allowedHosts().stream()
                .map(host -> host.toLowerCase(Locale.ROOT)).toList());
        StrictHttpFirewall firewall = new StrictHttpFirewall();
        firewall.setAllowedHostnames(host -> hosts.contains(host.toLowerCase(Locale.ROOT)));
        return firewall;
    }

    /**
     * A {@code @Bean} method because the handler is a Spring Security class that the framework picks up by type; the
     * status it answers with (403, for a Host that is not allowed) is the choice made here.
     */
    @Bean
    RequestRejectedHandler requestRejectedHandler() {
        return new HttpStatusRequestRejectedHandler(HttpStatus.FORBIDDEN.value());
    }

    @Bean
    @Order(3)
    SecurityFilterChain mcpSecurity(HttpSecurity http, McpBearerAuthenticationProvider bearerTokens,
            OAuthBearerEntryPoint bearerEntryPoint, TransportOriginAuthorization origin) throws Exception {
        AuthenticationManager agents = new ProviderManager(bearerTokens);
        AccessDeniedHandlerImpl forbidden = new AccessDeniedHandlerImpl();
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // the CSRF filter keeps answering a request without a bearer token that it checks (the handler below turns
                // its refusal into the bearer challenge), but its token is kept nowhere: the default repository would keep
                // it in a new HTTP session, made for every such request
                .csrf(csrf -> csrf.csrfTokenRepository(new NoStoredCsrfTokens()))
                .exceptionHandling(ex -> ex.accessDeniedHandler((request, response, denied) -> {
                    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
                    boolean unauthenticated = auth == null || !auth.isAuthenticated()
                            || auth instanceof AnonymousAuthenticationToken;
                    boolean hasCookies = request.getCookies() != null && request.getCookies().length > 0;
                    if (denied instanceof CsrfException && unauthenticated && !hasCookies) {
                        bearerEntryPoint.commence(request, response,
                                new InsufficientAuthenticationException("Bearer token required", denied));
                        return;
                    }
                    forbidden.handle(request, response, denied);
                }))
                .authorizeHttpRequests(requests -> requests
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(EndpointRequest.to(HealthEndpoint.class)).access(origin)
                        .anyRequest().access(AuthorizationManagers.allOf(origin,
                                AuthenticatedAuthorizationManager.authenticated())))
                .oauth2ResourceServer(resource -> resource
                        .authenticationManagerResolver(request -> agents)
                        .authenticationEntryPoint(bearerEntryPoint))
                .build();
    }
}
