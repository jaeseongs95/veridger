// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Edge-case tests for {@link BoundedStreamableServerTransportProvider} covering OAuth OFF live-family refusal,
 * invalid/overlong session IDs, null factory recovery refusal, multi-session per-principal LRU eviction, and concurrent
 * pending principal admissions.
 */
class BoundedTransportRecoveryEdgeBoundaryTest {

    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"oauth-client\",\"version\":\"1.0\"}}}";
    private static final String NOTIFICATION = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    private static final String SHARED_SECRET = "edge-boundary-test-secret-value";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    private final JacksonMcpJsonMapper mcpMapper = new JacksonMcpJsonMapper(rawMapper);
    private final List<BoundedStreamableServerTransportProvider> transports = new ArrayList<>();

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        for (BoundedStreamableServerTransportProvider t : transports) {
            t.closeGracefully().block();
        }
        transports.clear();
    }

    @Test
    @DisplayName("OAuth OFF policy rejects session recovery via useOAuthTokens, and null factory or overlong session IDs return 404")
    void oauthOffNullFactoryAndOverlongSessionIdRejectRecovery() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-1");
        Clock fixed = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);

        BoundedStreamableServerTransportProvider issuer = newTransport(4L, 2L, SHARED_SECRET, fixed);
        issuer.setSessionFactory(mockFactory());
        String validSignedId = initializeSession(issuer, caller);

        // 1. Overlong (>128 chars) and non-printable session IDs fail isValidRecoverableSessionId -> 404
        BoundedStreamableServerTransportProvider checker = newTransport(4L, 2L, SHARED_SECRET, fixed);
        checker.setSessionFactory(mockFactory());
        checker.useLiveFamilies(f -> true);
        assertThat(sendPost(checker, "a".repeat(129), NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
        assertThat(sendPost(checker, "bad\u007fid.tag", NOTIFICATION, caller).statusCode().value()).isEqualTo(404);

        // 2. Recovery when sessionFactory == null returns 404
        BoundedStreamableServerTransportProvider noFactory = newTransport(4L, 2L, SHARED_SECRET, fixed);
        noFactory.useLiveFamilies(f -> true);
        assertThat(sendPost(noFactory, validSignedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);

        // 3. Recovery with useOAuthTokens when OAuthEndpointPolicy reports OFF returns 404 without calling isFamilyLive
        BoundedStreamableServerTransportProvider offPolicyTransport = newTransport(4L, 2L, SHARED_SECRET, fixed);
        offPolicyTransport.setSessionFactory(mockFactory());
        OAuthTokenService tokenService = mock(OAuthTokenService.class);
        OAuthEndpointPolicy offPolicy = mock(OAuthEndpointPolicy.class);
        when(offPolicy.effectiveState()).thenReturn(OAuthOperationalState.OFF);
        ObjectProvider<OAuthEndpointPolicy> policyProvider = new ObjectProvider<>() {
            @Override
            public OAuthEndpointPolicy getIfAvailable() {
                return offPolicy;
            }
        };
        LedgerMcpProperties mcpProps = new LedgerMcpProperties(
                "mcp-agent-token-123456", List.of("127.0.0.1"), List.of(), DataSize.ofKilobytes(64),
                Duration.ofSeconds(5), Duration.ofMinutes(10), 10L, Duration.ofSeconds(30),
                new LedgerMcpProperties.OAuth(false, null, null, null, false, 10,
                        Duration.ofMinutes(15), Duration.ofDays(30), Duration.ofMinutes(5), Duration.ofDays(90)));
        offPolicyTransport.useOAuthTokens(tokenService, mcpProps, policyProvider);

        assertThat(sendPost(offPolicyTransport, validSignedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
    }

    @Test
    @DisplayName("Per-principal cap evicts oldest idle session among multiple idle sessions and handles concurrent pending initializations")
    void perPrincipalEvictionAndConcurrentPendingAdmissions() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:cccc2222dddd", "client-b", "fam-2");
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-13T10:00:00Z"));
        Clock mutableClock = new Clock() {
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

        // Allow up to 2 sessions per principal: create s1 at T0, s2 at T0+10s, touch s1 at T0+20s, create s3 at T0+30s
        BoundedStreamableServerTransportProvider transport = newTransport(6L, 2L, SHARED_SECRET, mutableClock);
        transport.setSessionFactory(mockFactory());

        String s1 = initializeSession(transport, caller);
        now.set(now.get().plusSeconds(10));
        String s2 = initializeSession(transport, caller);
        now.set(now.get().plusSeconds(10));
        assertThat(sendPost(transport, s1, NOTIFICATION, caller).statusCode().value()).isEqualTo(202);
        now.set(now.get().plusSeconds(10));
        String s3 = initializeSession(transport, caller);
        assertThat(s3).isNotEqualTo(s1).isNotEqualTo(s2);
        assertThat(transport.activeSessionCount()).isEqualTo(2);

        // Concurrent initializations for the same principal bump pendingByPrincipal to 2 and decrement cleanly 2 -> 1 -> removed
        BoundedStreamableServerTransportProvider concurrent = newTransport(6L, 3L, SHARED_SECRET, mutableClock);
        CountDownLatch twoEntered = new CountDownLatch(2);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger seq = new AtomicInteger();
        McpStreamableServerSession.Factory gatedFactory = initRequest -> {
            twoEntered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            McpStreamableServerSession session = mock(McpStreamableServerSession.class);
            when(session.getId()).thenReturn("conc-" + seq.incrementAndGet());
            when(session.closeGracefully()).thenReturn(Mono.empty());
            McpSchema.InitializeResult result = mock(McpSchema.InitializeResult.class);
            return new McpStreamableServerSession.McpStreamableServerSessionInit(session, Mono.just(result));
        };
        concurrent.setSessionFactory(gatedFactory);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> f1 = pool.submit(() -> initializeSession(concurrent, caller));
            Future<String> f2 = pool.submit(() -> initializeSession(concurrent, caller));
            assertThat(twoEntered.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            assertThat(f1.get(5, TimeUnit.SECONDS)).contains(".");
            assertThat(f2.get(5, TimeUnit.SECONDS)).contains(".");
            assertThat(concurrent.activeSessionCount()).isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    private BoundedStreamableServerTransportProvider newTransport(long maxSessions, long perPrincipal, String secret,
            Clock clock) {
        BoundedStreamableServerTransportProvider provider = new BoundedStreamableServerTransportProvider(
                mcpMapper, "/mcp", false, null, Duration.ofMinutes(5), maxSessions, perPrincipal, secret, clock);
        transports.add(provider);
        return provider;
    }

    private static OAuthCallerAuthentication oauthAuth(String author, String clientId, String familyId) {
        return new OAuthCallerAuthentication(new AuthenticatedOAuthCaller(
                AuthorId.of(author), clientId, familyId, "mcp:tools"));
    }

    private static McpStreamableServerSession.Factory mockFactory() {
        AtomicInteger counter = new AtomicInteger();
        return initRequest -> {
            McpStreamableServerSession session = mock(McpStreamableServerSession.class);
            when(session.getId()).thenReturn("raw-" + counter.incrementAndGet());
            when(session.accept(any(McpSchema.JSONRPCNotification.class))).thenReturn(Mono.empty());
            when(session.closeGracefully()).thenReturn(Mono.empty());
            McpSchema.InitializeResult result = mock(McpSchema.InitializeResult.class);
            return new McpStreamableServerSession.McpStreamableServerSessionInit(session, Mono.just(result));
        };
    }

    private String initializeSession(BoundedStreamableServerTransportProvider transport, OAuthCallerAuthentication auth)
            throws Exception {
        ServerResponse response = sendPost(transport, null, INITIALIZE, auth);
        assertThat(response.statusCode().value()).isEqualTo(200);
        return response.headers().getFirst(HttpHeaders.MCP_SESSION_ID);
    }

    private ServerResponse sendPost(BoundedStreamableServerTransportProvider transport, String sessionId, String body,
            OAuthCallerAuthentication auth) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            MockHttpServletRequest servlet = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
            servlet.setUserPrincipal(auth);
            servlet.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
            servlet.setContentType(MediaType.APPLICATION_JSON_VALUE);
            servlet.setContent(body.getBytes(StandardCharsets.UTF_8));
            if (sessionId != null) {
                servlet.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
            }
            ServerRequest request = ServerRequest.create(servlet, List.of(new StringHttpMessageConverter()));
            HandlerFunction<ServerResponse> handler = transport.getRouterFunction().route(request).orElseThrow();
            return handler.handle(request);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
