// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.HttpStatusRequestRejectedHandler;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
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
    // Fallback beans: the handlers of the server, which implement the same interfaces, stay the ones injected by interface
    @Bean
    @Fallback
    BearerTokenAuthenticationEntryPoint bearerTokenEntryPoint() {
        return new BearerTokenAuthenticationEntryPoint();
    }

    @Bean
    @Fallback
    AccessDeniedHandlerImpl forbiddenHandler() {
        return new AccessDeniedHandlerImpl();
    }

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

    /**
     * The manager of the bearer tokens, behind a resolver. A {@code @Bean} method because Spring Security makes a bean of the
     * type {@code AuthenticationManager} the global manager, the parent of every chain ({@code AuthenticationConfiguration}
     * looks it up by type, default candidate or not): the resolver is a bean, the manager behind it is none.
     */
    @Bean
    AuthenticationManagerResolver<HttpServletRequest> agentAuthentication(McpBearerAuthenticationProvider bearerTokens) {
        AuthenticationManager agents = new ProviderManager(bearerTokens);
        return ignored -> agents;
    }

    @Bean
    @Order(4)
    SecurityFilterChain mcpSecurity(HttpSecurity http, AuthenticationManagerResolver<HttpServletRequest> agentAuthentication,
            OAuthBearerEntryPoint bearerEntryPoint, TransportOriginAuthorization origin,
            NoStoredCsrfTokens csrfTokens, McpAccessDeniedHandler accessDenied, LedgerMcpProperties properties,
            McpServerStreamableHttpProperties streamableProperties) {
        if (!properties.allowedOrigins().isEmpty()) {
            http.cors(cors -> cors.configurationSource(
                    corsConfigurationSource(streamableProperties.getMcpEndpoint(), properties.allowedOrigins())));
        }
        return http
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // the CSRF filter keeps answering a request without a bearer token that it checks (the handler below turns
                // its refusal into the bearer challenge), but its token is kept nowhere: the default repository would keep
                // it in a new HTTP session, made for every such request
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens))
                .exceptionHandling(ex -> ex.accessDeniedHandler(accessDenied))
                .authorizeHttpRequests(requests -> requests
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(EndpointRequest.to(HealthEndpoint.class)).access(origin)
                        .anyRequest().access(AuthorizationManagers.allOf(origin,
                                AuthenticatedAuthorizationManager.authenticated())))
                .oauth2ResourceServer(resource -> resource
                        .authenticationManagerResolver(agentAuthentication)
                        .authenticationEntryPoint(bearerEntryPoint))
                .build();
    }

    /**
     * The CORS configuration of the MCP endpoint when allowed origins are configured: the configured origins with the
     * Streamable HTTP MCP methods/headers and {@code Access-Control-Expose-Headers: Mcp-Session-Id} without
     * credentials. Applied strictly to the MCP endpoint so {@code /healthz} keeps its own origin status contract.
     */
    static CorsConfigurationSource corsConfigurationSource(String mcpEndpoint, List<String> allowedOrigins) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(List.copyOf(allowedOrigins));
        config.setAllowedMethods(List.of("GET", "POST", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept", "MCP-Protocol-Version",
                "Mcp-Session-Id", "Last-Event-ID"));
        config.setExposedHeaders(List.of("Mcp-Session-Id"));
        config.setAllowCredentials(false);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration(mcpEndpoint, config);
        return source;
    }
}
