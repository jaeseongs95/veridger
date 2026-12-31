// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.DispatcherType;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.oauth2.server.authorization.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.web.NimbusJwkSetEndpointFilter;
import org.springframework.security.oauth2.server.authorization.web.OAuth2ClientRegistrationEndpointFilter;
import org.springframework.security.oauth2.server.resource.web.OAuth2ProtectedResourceMetadataFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.Http403ForbiddenEntryPoint;
import org.springframework.security.web.authentication.preauth.AbstractPreAuthenticatedProcessingFilter;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.security.NoStoredCsrfTokens;
import org.veridger.mcp.security.PublicRequestSizeFilter;
import org.veridger.mcp.security.TransportOriginAuthorization;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code @Order(2)} stateless security chain for public OAuth 2.1 discovery, JWKS, dynamic client registration, token
 * exchange, and revocation endpoints. Each of them is a filter of Spring Security, with the converters, providers,
 * documents and answers of this package in place of its own. The chain matches the paths of this server alone, so no
 * other endpoint of the framework is reachable.
 *
 * <p>The browser rules are the ones of {@code /mcp}, with the same setting ({@code ledger.mcp.allowed-origins}): a
 * request that carries an Origin header is allowed only from a configured origin, and cross-origin access (CORS) is
 * granted to those origins only. With no configured origin there is no CORS at all, so no page of another origin can
 * read an answer or send a preflighted request, and a request that carries any Origin is refused
 * ({@link OAuthRequestGate}). These endpoints authenticate no request by a cookie or a session; the CSRF filter, which
 * the authorization server configurer turns off for its own endpoints, stays on for registration and is bound to the
 * same origin check ({@link OAuthEndpointCsrf}).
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
    FilterRegistrationBean<OAuthFailureDocument> oauthFailureDocument(
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        FilterRegistrationBean<OAuthFailureDocument> registration =
                new FilterRegistrationBean<>(new OAuthFailureDocument(errors));
        registration.setDispatcherTypes(DispatcherType.ERROR);
        return registration;
    }

    @Bean
    @Order(2)
    SecurityFilterChain oauthEndpointsSecurity(HttpSecurity http, LedgerMcpProperties properties,
            TransportOriginAuthorization origin, NoStoredCsrfTokens csrfTokens, OAuthEndpointPolicy policy,
            PublicRequestSizeFilter size,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors, OAuthTokenService tokens,
            JsonMapper json, OAuthAdminService admin, OAuthKeyBootstrapService bootstrap, OAuthKeyStore keyStore) {
        OAuthClientAuthentication clients = new OAuthClientAuthentication(tokens);
        OAuthTokenGrant grant = new OAuthTokenGrant(policy, tokens, json);
        OAuthTokenRevocation revocation = new OAuthTokenRevocation(policy, tokens);
        OAuthRefusalHandler refusals = new OAuthRefusalHandler(errors);
        OAuth2ProtectedResourceMetadataFilter resourceMetadata = new OAuth2ProtectedResourceMetadataFilter();
        resourceMetadata.setProtectedResourceMetadataCustomizer(new OAuthResourceMetadata(policy));
        http.addFilterBefore(resourceMetadata, AbstractPreAuthenticatedProcessingFilter.class)
                .addFilterBefore(new NimbusJwkSetEndpointFilter(new OAuthPublicKeys(policy, bootstrap, keyStore),
                        WELL_KNOWN_JWKS), AbstractPreAuthenticatedProcessingFilter.class);
        // without dynamic registration there is no endpoint at the path, and it is answered like any unknown one
        if (properties.oauth().dcrEnabled()) {
            http.addFilterAfter(registration(new OAuthClientRegistration(policy, admin, json, errors)),
                    AuthorizationFilter.class);
        }
        return http
                .with(new OAuth2AuthorizationServerConfigurer(), server -> server
                        .registeredClientRepository(new NoFrameworkClients())
                        .authorizationServerSettings(AuthorizationServerSettings.builder()
                                .issuer(policy.issuer())
                                .tokenEndpoint(TOKEN_PATH)
                                .tokenRevocationEndpoint(REVOKE_PATH)
                                .jwkSetEndpoint(WELL_KNOWN_JWKS)
                                .build())
                        .clientAuthentication(endpoint -> endpoint
                                .authenticationConverters(converters -> only(converters, clients))
                                .authenticationProviders(providers -> only(providers, clients))
                                .errorResponseHandler(refusals))
                        .tokenEndpoint(endpoint -> endpoint
                                .accessTokenRequestConverters(converters -> only(converters, grant))
                                .authenticationProviders(providers -> only(providers, grant))
                                .accessTokenResponseHandler(grant)
                                .errorResponseHandler(refusals))
                        .tokenRevocationEndpoint(endpoint -> endpoint
                                .revocationRequestConverters(converters -> only(converters, revocation))
                                .authenticationProviders(providers -> only(providers, revocation))
                                .revocationResponseHandler(revocation)
                                .errorResponseHandler(refusals))
                        .authorizationServerMetadataEndpoint(endpoint -> endpoint
                                .authorizationServerMetadataCustomizer(new OAuthServerMetadata(policy)))
                        .authorizationEndpoint(endpoint -> endpoint.authenticationProviders(List::clear))
                        .tokenIntrospectionEndpoint(endpoint -> endpoint.authenticationProviders(List::clear)))
                .securityMatcher(WELL_KNOWN_RESOURCE, WELL_KNOWN_RESOURCE_SUB, WELL_KNOWN_AUTH_SERVER, WELL_KNOWN_JWKS,
                        REGISTER_PATH, TOKEN_PATH, REVOKE_PATH)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .cors(cors -> cors.configurationSource(corsConfigurationSource(properties.allowedOrigins())))
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokens)
                        .csrfTokenRequestHandler(OAuthEndpointCsrf.handler(origin::allows)))
                // the authorization server configurer would answer every refused request with 401
                .exceptionHandling(handling -> handling.authenticationEntryPoint(new Http403ForbiddenEntryPoint()))
                .addFilterAfter(new OAuthRequestGate(policy, origin, size, errors, properties.oauth().dcrEnabled()),
                        CsrfFilter.class)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, WELL_KNOWN_RESOURCE, WELL_KNOWN_RESOURCE_SUB,
                                WELL_KNOWN_AUTH_SERVER, WELL_KNOWN_JWKS).access(origin)
                        .requestMatchers(HttpMethod.POST, REGISTER_PATH, TOKEN_PATH, REVOKE_PATH).access(origin)
                        .anyRequest().denyAll())
                .build();
    }

    private static OAuth2ClientRegistrationEndpointFilter registration(OAuthClientRegistration endpoint) {
        OAuth2ClientRegistrationEndpointFilter filter =
                new OAuth2ClientRegistrationEndpointFilter(new ProviderManager(endpoint), REGISTER_PATH);
        filter.setAuthenticationConverter(endpoint);
        filter.setAuthenticationSuccessHandler(endpoint);
        filter.setAuthenticationFailureHandler(endpoint);
        return filter;
    }

    private static <T> void only(List<T> defaults, T ours) {
        defaults.clear();
        defaults.add(ours);
    }

    /**
     * The CORS configuration of the chain: none when no origin is configured (a preflight then gets no CORS header and
     * the browser refuses the request), otherwise the configured origins with the methods and headers of the endpoints
     * and without credentials.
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
