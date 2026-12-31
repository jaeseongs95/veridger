// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.util.unit.DataSize;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenPolicyService.EffectiveTokenPolicy;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OAuthTokenLifetimes;
import org.veridger.mcp.config.LedgerMcpProperties;

@VeridgerKind("UNIT")
@Isolated("captures the shared log of the OAuth entry point, which the other OAuth tests write to")
class OAuthEndpointPolicyDynamicTtlTest {

    private final List<AnnotationConfigApplicationContext> opened = new ArrayList<>();

    @AfterEach
    void close() {
        opened.forEach(AnnotationConfigApplicationContext::close);
    }

    /** The policy and the entry point as a container puts them together; the endpoint of the server stays at its default. */
    private AnnotationConfigApplicationContext server(LedgerMcpProperties properties, OAuthTokenPolicyService policies,
            Clock clock, OAuthSettingService settings) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        opened.add(context);
        context.registerBean(LedgerMcpProperties.class, () -> properties);
        context.registerBean(OAuthTokenPolicyService.class, () -> policies);
        context.registerBean(Clock.class, () -> clock);
        context.registerBean(OAuthSettingService.class, () -> settings);
        context.registerBean(BearerTokenAuthenticationEntryPoint.class, () -> new BearerTokenAuthenticationEntryPoint());
        context.register(OAuthEndpointPolicy.class, OAuthBearerEntryPoint.class);
        context.refresh();
        return context;
    }

    /** Runtime settings of the database in the given state that narrow nothing else. */
    private static OAuthSettingService runtimeState(OAuthOperationalState state) {
        OAuthSettingService service = mock(OAuthSettingService.class);
        when(service.resolveEffective(any())).thenReturn(new EffectiveSetting(state, false, 100, Duration.ofDays(7),
                List.of(), null, null));
        return service;
    }

    private static Clock mutableClock(AtomicReference<Instant> now) {
        return new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
    }

    private static LedgerMcpProperties oauthProperties(boolean enabled) {
        return new LedgerMcpProperties(
                "0123456789abcdef",
                List.of("127.0.0.1"),
                List.of(),
                DataSize.ofMegabytes(1),
                Duration.ofSeconds(5),
                Duration.ofMinutes(30),
                Duration.ofSeconds(30),
                new LedgerMcpProperties.OAuth(
                        enabled,
                        "https://mcp.example.com/mcp",
                        "https://admin.example.com",
                        Path.of("keys"),
                        false,
                        100,
                        Duration.ofMinutes(15),
                        Duration.ofDays(30),
                        Duration.ofMinutes(15),
                        Duration.ofDays(7)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6735")
    @Test
    @DisplayName("OAuthEndpointPolicy.tokenPolicy() caches reads within TTL, refreshes without restart, and preserves retired-key retention window")
    void tokenPolicyCachesRefreshesAndPreservesRetentionWindow() {
        LedgerMcpProperties properties = oauthProperties(true);

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T12:00:00Z"));
        OAuthTokenPolicyService policyService = mock(OAuthTokenPolicyService.class);
        OAuthEndpointPolicy endpointPolicy = server(properties, policyService, mutableClock(now),
                mock(OAuthSettingService.class)).getBean(OAuthEndpointPolicy.class);

        // 1. Unset in DB -> uses local.yaml defaults (15m / 30d); repeated calls within 5s hit DB once.
        when(policyService.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30)))
                .thenReturn(new EffectiveTokenPolicy(Duration.ofMinutes(15), Duration.ofDays(30), false, null, null));
        TokenPolicy initial = endpointPolicy.tokenPolicy();
        TokenPolicy cached = endpointPolicy.tokenPolicy();
        assertThat(initial.accessTokenTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(initial.refreshTokenTtl()).isEqualTo(Duration.ofDays(30));
        assertThat(cached).isSameAs(initial);
        verify(policyService, times(1)).resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30));

        // 2. Owner shortens TTL to 1m / 5m -> after cache TTL expires, new tokens use 1m/5m while retiredKeyLifetime
        //    and existingTokenRetentionWindow remain >= MAX_ACCESS_TTL (24h) so existing connections are never cut short.
        when(policyService.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30)))
                .thenReturn(new EffectiveTokenPolicy(Duration.ofMinutes(1), Duration.ofMinutes(5), true,
                        "passkey:owner", Instant.parse("2026-12-09T12:00:06Z")));
        now.set(Instant.parse("2026-12-09T12:00:06Z"));
        TokenPolicy updated = endpointPolicy.tokenPolicy();
        assertThat(updated.accessTokenTtl()).isEqualTo(Duration.ofMinutes(1));
        assertThat(updated.refreshTokenTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(updated.retiredKeyLifetime()).isGreaterThanOrEqualTo(OAuthTokenLifetimes.MAX_ACCESS);
        assertThat(endpointPolicy.existingTokenRetentionWindow())
                .isGreaterThanOrEqualTo(OAuthTokenLifetimes.MAX_ACCESS);
        verify(policyService, times(2)).resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6898")
    @Test
    @DisplayName("OAuthEndpointPolicy.tokenPolicy() keeps the cached policy until just before the cache period ends and reads it again when it ends")
    void tokenPolicyIsReadAgainWhenTheCachePeriodEnds() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T12:00:00Z"));
        OAuthTokenPolicyService policyService = mock(OAuthTokenPolicyService.class);
        when(policyService.resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30)))
                .thenReturn(new EffectiveTokenPolicy(Duration.ofMinutes(10), Duration.ofDays(14), true,
                        "passkey:owner", Instant.parse("2026-12-09T12:00:00Z")));
        OAuthEndpointPolicy endpointPolicy = server(oauthProperties(true), policyService, mutableClock(now),
                mock(OAuthSettingService.class)).getBean(OAuthEndpointPolicy.class);

        assertThat(endpointPolicy.tokenPolicy().accessTokenTtl()).isEqualTo(Duration.ofMinutes(10));
        now.set(Instant.parse("2026-12-09T12:00:00Z").plus(OAuthEndpointPolicy.POLICY_CACHE_TTL).minusMillis(1));
        assertThat(endpointPolicy.tokenPolicy().refreshTokenTtl()).isEqualTo(Duration.ofDays(14));
        verify(policyService, times(1)).resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30));

        now.set(Instant.parse("2026-12-09T12:00:00Z").plus(OAuthEndpointPolicy.POLICY_CACHE_TTL));
        assertThat(endpointPolicy.tokenPolicy().accessTokenTtl()).isEqualTo(Duration.ofMinutes(10));
        verify(policyService, times(2)).resolveEffective(Duration.ofMinutes(15), Duration.ofDays(30));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6736")
    @Test
    @DisplayName("OAuthBearerEntryPoint advertises RFC 9728 metadata when OAuth is enabled and logs structured challenge reasons")
    void bearerEntryPointAdvertisesMetadataAndClassifiesChallengeReasons() {
        OAuthBearerEntryPoint entryPoint = server(oauthProperties(true), mock(OAuthTokenPolicyService.class),
                Clock.systemUTC(), runtimeState(OAuthOperationalState.ON)).getBean(OAuthBearerEntryPoint.class);

        Logger logger = (Logger) LoggerFactory.getLogger(OAuthBearerEntryPoint.class);
        Level previousLevel = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.INFO);
        try {
            // 1. Missing Authorization header -> missing_bearer_token + resource_metadata URL
            MockHttpServletRequest missingAuth = new MockHttpServletRequest("POST", "/mcp");
            MockHttpServletResponse missingResp = new MockHttpServletResponse();
            entryPoint.commence(missingAuth, missingResp, new BadCredentialsException("missing"));
            assertThat(missingResp.getStatus()).isEqualTo(401);
            assertThat(missingResp.getHeader(HttpHeaders.WWW_AUTHENTICATE))
                    .contains("https://mcp.example.com/.well-known/oauth-protected-resource");

            // 2. Blank Authorization header -> missing_bearer_token
            MockHttpServletRequest blankAuth = new MockHttpServletRequest("GET", "/mcp");
            blankAuth.addHeader(HttpHeaders.AUTHORIZATION, "   ");
            entryPoint.commence(blankAuth, new MockHttpServletResponse(), new BadCredentialsException("blank"));

            // 3. Explicit OAuth2Error code -> logs that error code
            MockHttpServletRequest invalidTokenReq = new MockHttpServletRequest("POST", "/mcp");
            invalidTokenReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer expired-jwt");
            entryPoint.commence(invalidTokenReq, new MockHttpServletResponse(),
                    new OAuth2AuthenticationException(new OAuth2Error("invalid_token")));

            // 4. Non-OAuth AuthenticationException with non-blank Authorization -> authentication_failed
            MockHttpServletRequest badStaticTokenReq = new MockHttpServletRequest("POST", "/mcp");
            badStaticTokenReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer wrong-static");
            entryPoint.commence(badStaticTokenReq, new MockHttpServletResponse(),
                    new BadCredentialsException("bad static token"));

            // 5. A token without the scope that is needed -> 403 insufficient_scope
            MockHttpServletRequest forbiddenReq = new MockHttpServletRequest("POST", "/mcp");
            forbiddenReq.addHeader(HttpHeaders.AUTHORIZATION, "Bearer narrow-token");
            MockHttpServletResponse forbiddenResp = new MockHttpServletResponse();
            entryPoint.commence(forbiddenReq, forbiddenResp, new OAuth2AuthenticationException(
                    new BearerTokenError("insufficient_scope", HttpStatus.FORBIDDEN, "scope required", null)));
            assertThat(forbiddenResp.getStatus()).isEqualTo(403);

            List<String> logs = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(logs).contains(
                    "mcp bearer challenge: status=401 method=POST reason=missing_bearer_token",
                    "mcp bearer challenge: status=401 method=GET reason=missing_bearer_token",
                    "mcp bearer challenge: status=401 method=POST reason=invalid_token",
                    "mcp bearer challenge: status=401 method=POST reason=authentication_failed",
                    "mcp bearer challenge: status=403 method=POST reason=insufficient_scope");
            assertThat(logs).noneMatch(line -> line.contains("expired-jwt") || line.contains("wrong-static")
                    || line.contains("narrow-token"));
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previousLevel);
        }

        // Disabled OAuth leaves Spring Security's default entry point untouched
        OAuthBearerEntryPoint disabledEntryPoint = server(oauthProperties(false), mock(OAuthTokenPolicyService.class),
                Clock.systemUTC(), mock(OAuthSettingService.class)).getBean(OAuthBearerEntryPoint.class);
        MockHttpServletResponse disabledResp = new MockHttpServletResponse();
        disabledEntryPoint.commence(new MockHttpServletRequest("POST", "/mcp"), disabledResp,
                new BadCredentialsException("missing"));
        assertThat(disabledResp.getStatus()).isEqualTo(401);
        assertThat(disabledResp.getHeader(HttpHeaders.WWW_AUTHENTICATE))
                .doesNotContain("https://mcp.example.com/.well-known/oauth-protected-resource");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6899")
    @Test
    @DisplayName("OAuthBearerEntryPoint names no resource_metadata while OAuth is turned off at run time, and keeps the error of the challenge")
    void bearerEntryPointNamesNoMetadataWhileOAuthIsOff() {
        OAuthBearerEntryPoint entryPoint = server(oauthProperties(true), mock(OAuthTokenPolicyService.class),
                Clock.systemUTC(), runtimeState(OAuthOperationalState.OFF)).getBean(OAuthBearerEntryPoint.class);

        MockHttpServletResponse missing = new MockHttpServletResponse();
        entryPoint.commence(new MockHttpServletRequest("POST", "/mcp"), missing, new BadCredentialsException("missing"));
        assertThat(missing.getStatus()).isEqualTo(401);
        assertThat(missing.getHeaders(HttpHeaders.WWW_AUTHENTICATE)).containsExactly("Bearer");

        MockHttpServletRequest malformedRequest = new MockHttpServletRequest("POST", "/mcp");
        malformedRequest.addHeader(HttpHeaders.AUTHORIZATION, "Bearer a b");
        MockHttpServletResponse malformed = new MockHttpServletResponse();
        entryPoint.commence(malformedRequest, malformed, new OAuth2AuthenticationException(new BearerTokenError(
                "invalid_request", HttpStatus.BAD_REQUEST, "Bearer token is malformed", "https://errors.example/b",
                "mcp:tools")));
        assertThat(malformed.getStatus()).isEqualTo(400);
        assertThat(malformed.getHeaders(HttpHeaders.WWW_AUTHENTICATE)).containsExactly("Bearer error=\"invalid_request\", "
                + "error_description=\"Bearer token is malformed\", error_uri=\"https://errors.example/b\", "
                + "scope=\"mcp:tools\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6737")
    @Test
    @DisplayName("OAuthCallerAuthentication exposes verified caller attributes and isolates sessionKey by author and client")
    void callerAuthenticationExposesCallerAttributes() {
        OAuthCallerAuthentication auth = new OAuthCallerAuthentication(
                new AuthenticatedOAuthCaller(AuthorId.of("oauth:agent1"), "oc_client_1", "fam_1", "mcp:tools"));

        assertThat(auth.isAuthenticated()).isTrue();
        assertThat(auth.authorId()).isEqualTo(AuthorId.of("oauth:agent1"));
        assertThat(auth.clientId()).isEqualTo("oc_client_1");
        assertThat(auth.familyId()).isEqualTo("fam_1");
        assertThat(auth.sessionKey()).isEqualTo("oauth:oauth:agent1|oc_client_1");
        assertThat(auth.getPrincipal()).isEqualTo("oauth:agent1");
        assertThat(auth.getCredentials()).isEqualTo("");
        assertThat(auth.getName()).isEqualTo("oauth:oauth:agent1");
    }
}
