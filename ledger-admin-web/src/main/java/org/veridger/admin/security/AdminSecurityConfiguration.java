// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.boot.security.autoconfigure.web.servlet.PathRequest;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.annotation.web.configurers.SessionManagementConfigurer;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2LoginAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.DefaultRedirectStrategy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.DelegatingAuthenticationEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.logout.LogoutFilter;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.firewall.HttpFirewall;
import org.springframework.security.web.firewall.RequestRejectedHandler;
import org.springframework.security.web.firewall.StrictHttpFirewall;
import org.springframework.security.web.header.HeaderWriterFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.AndRequestMatcher;
import org.springframework.security.web.util.matcher.RequestHeaderRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.webauthn.authentication.WebAuthnAuthenticationFilter;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.admin.app.AdminMode;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.admin.console.OAuthUiProperties;
import org.veridger.admin.page.PageAssets;
import org.veridger.admin.page.PageRenderer;
import org.veridger.admin.passkey.EnrollmentTokenService;
import org.veridger.admin.passkey.OwnerAccounts;
import org.veridger.admin.passkey.PasskeyEndpointGate;
import org.veridger.admin.passkey.PasskeyLoginGuard;
import org.veridger.admin.passkey.PasskeyRelyingParty;
import org.veridger.admin.reauth.OidcReauthSupport;
import org.veridger.admin.session.AdminSessionContextRepository;
import org.veridger.admin.session.AdminSessionFilter;
import org.veridger.admin.session.AdminSessionLogoutHandler;
import org.veridger.admin.web.BrowserNavigation;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;

/**
 * The security of the admin web, all of it Spring Security in one filter chain: the Host allow list (the firewall refuses
 * any other Host with 403, before anything else runs: the guard against DNS rebinding), the sign-in the owner chose
 * ({@code ledger.admin.sign-in}: the admin token with {@code formLogin} of the application's own page, OpenID Connect
 * {@code oauth2Login} for the one e-mail address of the owner, or a passkey with {@code webAuthn}), the one-time code of the
 * owner's shell ({@code oneTimeTokenLogin}) that reaches the registration of a
 * passkey, the admin token as the bearer of the JSON endpoints below {@code /api} (it reads, and it writes only when the owner
 * signs in with that token), the CSRF token with the session cookie of Spring
 * Boot ({@code SameSite=Strict}; a bearer request has no cookie to protect, so Spring Security asks it for no CSRF token), a new
 * session id after the sign-in (fixation protection), the delay after many failed attempts and
 * the headers (CSP and the rest). Once signed in as the owner, console mutations are authorized by the authenticated session
 * and CSRF token without redundant per-write passkey re-approval.
 *
 * <p>In setup mode (no JDBC driver, so no database to keep a passkey in) nothing but the login page and the health check is
 * open: the page says to register the driver with the command line tool.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class AdminSecurityConfiguration {

    /** How long the sign-in with a one-time code lasts: the time to register a passkey. */
    private static final int ENROLLMENT_SECONDS = 900;

    /**
     * No inline script or style: the pages load their script and style from the application itself. Nobody may frame the
     * pages, and forms post only back to the application.
     */
    static final String CONTENT_SECURITY_POLICY = "default-src 'self'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; font-src 'self'; connect-src 'self'; frame-ancestors 'none'; "
            + "form-action 'self'; base-uri 'none'; object-src 'none'";

    /**
     * A {@code @Bean} method because the firewall is a Spring Security type that the framework picks up by type and that
     * is configured with the allowed hosts of this application ({@link AllowedHosts}); it has no constructor the
     * container could fill.
     */
    @Bean
    HttpFirewall httpFirewall(AllowedHosts hosts) {
        StrictHttpFirewall firewall = new StrictHttpFirewall();
        firewall.setAllowedHostnames(hosts::allows);
        return firewall;
    }

    /**
     * A request the firewall refuses: 403 DNS_REBINDING_BLOCKED when the Host is the reason, 400 for any other.
     * A {@code @Bean} method because the handler is the one-method interface of Spring Security, which the framework picks
     * up by type, made here from the resolver that hands the failure to the error advice.
     */
    @Bean
    RequestRejectedHandler requestRejectedHandler(AllowedHosts hosts,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver resolver) {
        return (request, response, rejected) -> resolver.resolveException(request, response, null,
                hosts.allows(request.getServerName()) ? new ErrorResponseException(HttpStatus.BAD_REQUEST, rejected)
                        : new AdminException(AdminCode.DNS_REBINDING_BLOCKED, List.of(), rejected));
    }

    /** A {@code @Bean} method because it wraps the session repository of Spring Security, which is not a bean of its own. */
    @Bean
    SessionFormTokens sessionFormTokens() {
        return new SessionFormTokens(new HttpSessionCsrfTokenRepository());
    }

    /** The redirects of the sign-in chain, one bean for the handlers and filters that answer with one. */
    @Bean
    DefaultRedirectStrategy redirectStrategy() {
        return new DefaultRedirectStrategy();
    }

    /**
     * The manager of the bearer tokens, behind a resolver. A {@code @Bean} method because Spring Security makes a bean of the
     * type {@code AuthenticationManager} the global manager, the parent of every chain ({@code AuthenticationConfiguration}
     * looks it up by type, default candidate or not): the resolver is a bean, the manager behind it is none.
     */
    @Bean
    AuthenticationManagerResolver<HttpServletRequest> adminBearerAuthentication(AdminTokenProvider tokens) {
        AuthenticationManager bearer = new ProviderManager(tokens);
        return _ -> bearer;
    }

    @Bean
    SecurityFilterChain adminSecurity(HttpSecurity http, AdminMode mode, LedgerAdminProperties properties,
            AuthenticationManagerResolver<HttpServletRequest> bearer, SecurityFailures failures, ObjectProvider<ClientRegistrationRepository> clients,
            OwnerOidcUserService owners, ServerProperties server, ObjectProvider<PasskeyRelyingParty> parties,
            ObjectProvider<PasskeyLoginGuard> guards, ObjectProvider<PasskeyEndpointGate> gates,
            ObjectProvider<EnrollmentTokenService> codes, AdminSessionContextRepository sessionContextRepository,
            AdminSessionFilter sessionFilter, AdminSessionLogoutHandler sessionLogoutHandler,
            OAuthUiProperties oauth, OidcReauthSupport oidcReauth,
            CorrelatedAuthorizationRequestRepository oauth2AuthRequests, SessionFormTokens formTokens,
            RequestCache pagesAskedFor, DefaultRedirectStrategy redirects) {
        boolean console = mode == AdminMode.CONSOLE;
        // off (the default), the OAuth surface does not exist and nothing of it is open; setup mode has no OAuth surface at all
        boolean oauthEntry = console && oauth.enabled();
        boolean oidc = properties.effectiveSignIn() == SignInMethod.OIDC;
        boolean passkeySignIn = properties.effectiveSignIn() == SignInMethod.PASSKEY;
        http
                .authorizeHttpRequests(requests -> {
                    requests.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                            .requestMatchers(EndpointRequest.to(HealthEndpoint.class)).permitAll()
                            .requestMatchers(PathRequest.toStaticResources().atCommonLocations()).permitAll()
                            .requestMatchers(PageAssets.FOLDER + "**").permitAll()
                            .requestMatchers("/login", "/login/ott", "/oauth2/authorization/**", "/login/oauth2/code/**")
                            .permitAll();
                    if (!console) {
                        // setup mode has no database to keep a passkey in: no sign-in, the page says how to register a driver
                        requests.anyRequest().denyAll();
                        return;
                    }
                    if (passkeySignIn) {
                        requests.requestMatchers("/login/webauthn", "/webauthn/authenticate/**").permitAll();
                    } else {
                        // one sign-in at a time: with the token or OpenID Connect the passkey is for approvals, never for signing in
                        requests.requestMatchers("/login/webauthn", "/webauthn/authenticate/**").denyAll();
                    }
                    if (oauthEntry) {
                        // OAuth 2.1 cross-site browser entry ONLY (exact GET /oauth/authorize, never a wildcard):
                        // consent, ready, complete, and /oauth/** all fall through to OWNER_AUTHORITY below.
                        requests.requestMatchers(HttpMethod.GET, "/oauth/authorize").permitAll();
                    }
                    requests.requestMatchers(HttpMethod.GET, "/api/session")
                            .hasAnyAuthority(AdminTokenProvider.OWNER_AUTHORITY, AdminTokenProvider.API_READ_AUTHORITY,
                                    OwnerAccounts.ENROLL_AUTHORITY)
                            .requestMatchers(HttpMethod.GET, "/api/**")
                            .hasAnyAuthority(AdminTokenProvider.OWNER_AUTHORITY, AdminTokenProvider.API_READ_AUTHORITY)
                            .requestMatchers("/api/**")
                            .hasAnyAuthority(AdminTokenProvider.OWNER_AUTHORITY, AdminTokenProvider.API_WRITE_AUTHORITY)
                            .requestMatchers(HttpMethod.DELETE, "/webauthn/register/**").denyAll()
                            // a passkey is registered only in the enrolment session of a one-time code, whatever the owner
                            // signed in with; the filters of the framework answer these paths before this rule is asked, so
                            // PasskeyEndpointGate enforces it in front of them, and this rule is the second line
                            .requestMatchers("/webauthn/register/**").hasAuthority(OwnerAccounts.ENROLL_AUTHORITY)
                            .requestMatchers("/passkeys")
                            .hasAnyAuthority(AdminTokenProvider.OWNER_AUTHORITY, OwnerAccounts.ENROLL_AUTHORITY)
                            .anyRequest().hasAuthority(AdminTokenProvider.OWNER_AUTHORITY);
                })
                .logout(logout -> {
                    logout.logoutUrl("/logout").logoutSuccessUrl("/login?logout").invalidateHttpSession(true);
                    String cookie = server.getServlet().getSession().getCookie().getName();
                    if (cookie != null) {
                        logout.deleteCookies(cookie);
                    }
                    logout.addLogoutHandler(sessionLogoutHandler);
                })
                .securityContext(context -> context.securityContextRepository(sessionContextRepository))
                .sessionManagement(session -> session.sessionFixation(
                        SessionManagementConfigurer.SessionFixationConfigurer::changeSessionId))
                // a request of nobody signed in makes no session: the page asked for before the sign-in is kept only in a
                // session the browser already has, and a CSRF token gets a new session only for a page that shows a form
                .requestCache(cache -> cache.requestCache(pagesAskedFor))
                .csrf(csrf -> csrf.csrfTokenRepository(formTokens))
                .exceptionHandling(errors -> errors.accessDeniedHandler(failures)
                        .authenticationEntryPoint(signInFirst(failures)))
                .oauth2ResourceServer(resource -> resource.authenticationManagerResolver(bearer)
                        .authenticationEntryPoint(failures))
                .headers(headers -> headers
                        .contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .frameOptions(HeadersConfigurer.FrameOptionsConfig::deny)
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER))
                        .permissionsPolicyHeader(policy -> policy.policy("camera=(), microphone=(), geolocation=()")));
        if (console) {
            // after the filter that writes the security headers, because this one ends some answers itself
            http.addFilterAfter(sessionFilter, HeaderWriterFilter.class);
            passkeys(http, failures, parties.getObject(), guards.getObject(), gates.getObject(), codes.getObject(),
                    sessionContextRepository, redirects);
        }
        if (console && properties.effectiveSignIn() == SignInMethod.TOKEN) {
            // the admin token as the password of the application's own page (the personal edition): the budget of checks
            // is in AdminTokenProvider, CSRF and the new session id after the sign-in are the defaults of this chain
            http.formLogin(form -> form.loginPage("/login").passwordParameter("token").defaultSuccessUrl("/")
                    .failureHandler(failures));
        }
        if (console && oidc) {
            ClientRegistrationRepository registrations = oidcRegistrations(clients);
            // PKCE for every client, also a confidential one (Spring Security: OAuth2AuthorizationRequestCustomizers.withPkce),
            // plus max_age=0 & prompt=login when triggered via /reauth/oidc step-up re-authentication.
            http.oauth2Login(login -> login.loginPage("/login").successHandler(oidcReauth.successHandler())
                    .authorizationEndpoint(endpoint -> endpoint
                            .authorizationRequestRepository(oauth2AuthRequests)
                            .authorizationRequestResolver(oidcReauth.authorizationRequestResolver(registrations)))
                    .userInfoEndpoint(user -> user.oidcUserService(owners))
                    .failureHandler(oidcReauth.failureHandler(failures))
                    .withObjectPostProcessor(new ObjectPostProcessor<OAuth2LoginAuthenticationFilter>() {
                        @Override
                        public <O extends OAuth2LoginAuthenticationFilter> O postProcess(O filter) {
                            // a step-up is accepted or refused here, before the filter stores anything of the sign-in
                            filter.setAuthenticationResultConverter(oidcReauth::signInResult);
                            return filter;
                        }
                    }));
        }
        return http.build();
    }

    /** The client registrations of the OpenID Connect sign-in, which cannot start without one. */
    static ClientRegistrationRepository oidcRegistrations(ObjectProvider<ClientRegistrationRepository> clients) {
        ClientRegistrationRepository registrations = clients.getIfAvailable();
        if (registrations == null) {
            throw new IllegalStateException("ledger.admin.sign-in=oidc needs a client registration "
                    + "(spring.security.oauth2.client.registration.*)");
        }
        return registrations;
    }

    /**
     * What a request that needs the sign-in gets when nobody is signed in: a browser that asks for a page goes to the login
     * page, any other request and every request of the JSON endpoints gets the 401 problem. It is the one entry point of the
     * chain and not a default of it: the form login and the OpenID Connect login add defaults with an Accept rule of their own,
     * which sends a request to the login page that did not ask for one.
     */
    private static AuthenticationEntryPoint signInFirst(SecurityFailures failures) {
        return DelegatingAuthenticationEntryPoint.builder()
                .addEntryPointFor(failures, PathPatternRequestMatcher.withDefaults().matcher("/api/**"))
                .addEntryPointFor(new LoginUrlAuthenticationEntryPoint("/login"), browserPages())
                .defaultEntryPoint(failures)
                .build();
    }

    /**
     * The requests of a browser that asks for a page ({@link BrowserNavigation}), by itself or through a page of this console
     * ({@link PageRenderer#fromPage}), and no other XMLHttpRequest: they go to the login page when nobody is signed in.
     */
    private static RequestMatcher browserPages() {
        RequestMatcher ajax = new RequestHeaderRequestMatcher("X-Requested-With", "XMLHttpRequest");
        return request -> BrowserNavigation.navigates(request) && (!ajax.matches(request) || PageRenderer.fromPage(request));
    }

    /**
     * Where the sign-in leads back to: the page a browser asked for ({@code GET} of a page, as {@link #browserPages()} reads
     * it) while nobody was signed in, kept in the session the browser already has. A request without a session is not kept,
     * so that it makes none; its sign-in leads to the start page. A {@code @Bean} method because the chain keeps the page in
     * it and {@link OidcReauthSupport} reads the page back from the same one.
     */
    @Bean
    HttpSessionRequestCache pagesAskedFor() {
        HttpSessionRequestCache cache = new HttpSessionRequestCache();
        cache.setRequestMatcher(new AndRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/**"),
                browserPages()));
        cache.setCreateSessionAllowed(false);
        return cache;
    }

    /**
     * The passkeys, on the WebAuthn support of Spring Security: the passkey sign-in and the registration endpoints (the default
     * registration page is off: it has an inline script, which the content security policy forbids, so the passkey page of the
     * application drives the endpoints), the delay after many failed attempts in front of the sign-in, and the one-time code of the
     * owner's shell as the way to reach the registration (the enrolment sign-in, which lasts a quarter of an hour and may do
     * nothing but register a passkey).
     */
    private static void passkeys(HttpSecurity http, SecurityFailures failures, PasskeyRelyingParty party,
            PasskeyLoginGuard guard, PasskeyEndpointGate gate, EnrollmentTokenService codes,
            AdminSessionContextRepository sessionContextRepository, DefaultRedirectStrategy redirects) {
        // the gate stands in front of the guard: a refused sign-in is not a check that counts against the budget
        http.addFilterBefore(guard, LogoutFilter.class).addFilterBefore(gate, PasskeyLoginGuard.class)
                .webAuthn(web -> web.rpName(party.rpName()).rpId(party.rpId()).allowedOrigins(party.origins())
                        .disableDefaultRegistrationPage(true)
                        .withObjectPostProcessor(new ObjectPostProcessor<WebAuthnAuthenticationFilter>() {
                            @Override
                            public <O extends WebAuthnAuthenticationFilter> O postProcess(O filter) {
                                filter.setSecurityContextRepository(sessionContextRepository);
                                return filter;
                            }
                        }))
                // loginPage: the application's own page, so Spring Security generates no default login page (which would also
                // take over GET /login and add its own passkey script, forbidden by the content security policy)
                .oneTimeTokenLogin(ott -> ott.tokenService(codes).loginPage("/login").loginProcessingUrl("/login/ott")
                        .showDefaultSubmitPage(false).tokenGenerationSuccessHandler((_, _, _) -> { })
                        .failureHandler(failures)
                        .successHandler((request, response, _) -> {
                            request.getSession().setMaxInactiveInterval(ENROLLMENT_SECONDS);
                            redirects.sendRedirect(request, response, "/passkeys");
                        }));
    }
}
