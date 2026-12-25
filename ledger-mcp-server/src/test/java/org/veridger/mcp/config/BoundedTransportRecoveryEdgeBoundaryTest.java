// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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
@VeridgerKind("UNIT")
class BoundedTransportRecoveryEdgeBoundaryTest {

    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"oauth-client\",\"version\":\"1.0\"}}}";
    private static final String NOTIFICATION = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    private static final String SHARED_SECRET = "edge-boundary-test-secret-value";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    @RegisterExtension
    private final TransportFixture fixture = new TransportFixture(rawMapper);

    @AfterEach
    void clearCaller() {
        SecurityContextHolder.clearContext();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6696")
    @Test
    @DisplayName("OAuth OFF policy rejects session recovery without asking the token service, and null factory or overlong session IDs return 404")
    void oauthOffNullFactoryAndOverlongSessionIdRejectRecovery() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-1");
        Clock fixed = Clock.fixed(Instant.parse("2026-12-13T10:00:00Z"), ZoneOffset.UTC);

        BoundedStreamableServerTransportProvider issuer = newTransport(4L, fixed);
        issuer.setSessionFactory(mockFactory());
        String validSignedId = initializeSession(issuer, caller);

        // 1. Overlong (>128 chars) and non-printable session IDs fail isValidRecoverableSessionId -> 404
        BoundedStreamableServerTransportProvider checker = newTransport(4L, fixed);
        checker.setSessionFactory(mockFactory());
        fixture.liveFamilies(checker, _ -> true);
        assertThat(sendPost(checker, "a".repeat(129), NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
        assertThat(sendPost(checker, "bad\u007fid.tag", NOTIFICATION, caller).statusCode().value()).isEqualTo(404);

        // 2. Recovery when sessionFactory == null returns 404
        BoundedStreamableServerTransportProvider noFactory = newTransport(4L, fixed);
        fixture.liveFamilies(noFactory, _ -> true);
        assertThat(sendPost(noFactory, validSignedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);

        // 3. Recovery when OAuthEndpointPolicy reports OFF returns 404 without calling isFamilyLive
        OAuthTokenService tokenService = mock(OAuthTokenService.class);
        when(tokenService.isFamilyLive(any(), any())).thenReturn(true);
        OAuthEndpointPolicy offPolicy = mock(OAuthEndpointPolicy.class);
        when(offPolicy.effectiveState()).thenReturn(OAuthOperationalState.OFF);
        BoundedStreamableServerTransportProvider offPolicyTransport = fixture.closedAfterTest(
                new BoundedStreamableServerTransportProvider(rawMapper, TransportFixture.streamable(false, null),
                        TransportFixture.settings(SHARED_SECRET, Duration.ofMinutes(5), 4L), fixed, tokenService,
                        offPolicy));
        offPolicyTransport.setSessionFactory(mockFactory());

        assertThat(sendPost(offPolicyTransport, validSignedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
        verifyNoInteractions(tokenService);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6697")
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

        // 4 sessions allow 2 per principal: create s1 at T0, s2 at T0+10s, touch s1 at T0+20s, create s3 at T0+30s
        BoundedStreamableServerTransportProvider transport = newTransport(4L, mutableClock);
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
        // s2 was idle the longest and is the one that is gone (with a family that is not live any more nothing recovers it)
        fixture.liveFamilies(transport, _ -> false);
        assertThat(sendPost(transport, s1, NOTIFICATION, caller).statusCode().value()).as("used last").isEqualTo(202);
        assertThat(sendPost(transport, s2, NOTIFICATION, caller).statusCode().value()).as("idle the longest").isEqualTo(404);

        // Two initializations at the same time hold a place each and give it back: a third session of the principal fits
        // 6 sessions allow 3 per principal
        BoundedStreamableServerTransportProvider concurrent = newTransport(6L, mutableClock);
        CountDownLatch twoEntered = new CountDownLatch(2);
        CompletableFuture<McpSchema.InitializeResult> release = new CompletableFuture<>();
        McpSchema.InitializeResult initialized = mock(McpSchema.InitializeResult.class);
        concurrent.setSessionFactory(gatedFactory(twoEntered, release));

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            try {
                Future<String> f1 = pool.submit(() -> initializeSession(concurrent, caller));
                Future<String> f2 = pool.submit(() -> initializeSession(concurrent, caller));
                assertThat(twoEntered.await(5, TimeUnit.SECONDS)).isTrue();
                release.complete(initialized);
                assertThat(f1.get(5, TimeUnit.SECONDS)).contains(".");
                assertThat(f2.get(5, TimeUnit.SECONDS)).contains(".");
                assertThat(concurrent.activeSessionCount()).isEqualTo(2);
                initializeSession(concurrent, caller);
                assertThat(concurrent.activeSessionCount()).as("a third session evicts none").isEqualTo(3);
            } finally {
                release.complete(initialized);
                pool.shutdownNow();
            }
        }
    }

    /** Creates a transport for {@code maxSessions} sessions, half of them (at most 16) per principal. */
    private BoundedStreamableServerTransportProvider newTransport(long maxSessions, Clock clock) {
        return fixture.create(false, null, Duration.ofMinutes(5), maxSessions, SHARED_SECRET, clock);
    }

    private static OAuthCallerAuthentication oauthAuth(String author, String clientId, String familyId) {
        return new OAuthCallerAuthentication(new AuthenticatedOAuthCaller(
                AuthorId.of(author), clientId, familyId, "mcp:tools"));
    }

    private static McpStreamableServerSession.Factory mockFactory() {
        AtomicInteger counter = new AtomicInteger();
        return _ -> {
            McpStreamableServerSession session = mock(McpStreamableServerSession.class);
            when(session.getId()).thenReturn("raw-" + counter.incrementAndGet());
            when(session.accept(any(McpSchema.JSONRPCNotification.class))).thenReturn(Mono.empty());
            when(session.closeGracefully()).thenReturn(Mono.empty());
            McpSchema.InitializeResult result = mock(McpSchema.InitializeResult.class);
            return new McpStreamableServerSession.McpStreamableServerSessionInit(session, Mono.just(result));
        };
    }

    /** Counts every session that starts down in {@code entered}; its initialization ends with {@code result}. */
    private static McpStreamableServerSession.Factory gatedFactory(CountDownLatch entered,
            CompletableFuture<McpSchema.InitializeResult> result) {
        AtomicInteger seq = new AtomicInteger();
        return _ -> {
            McpStreamableServerSession session = mock(McpStreamableServerSession.class);
            when(session.getId()).thenReturn("conc-" + seq.incrementAndGet());
            when(session.closeGracefully()).thenReturn(Mono.empty());
            entered.countDown();
            return new McpStreamableServerSession.McpStreamableServerSessionInit(session,
                    Mono.fromFuture(result, true));
        };
    }

    private String initializeSession(BoundedStreamableServerTransportProvider transport, OAuthCallerAuthentication auth)
            throws Exception {
        ServerResponse response = sendPost(transport, null, INITIALIZE, auth);
        assertThat(response.statusCode().value()).isEqualTo(200);
        return Objects.requireNonNull(response.headers().getFirst(HttpHeaders.MCP_SESSION_ID));
    }

    private ServerResponse sendPost(BoundedStreamableServerTransportProvider transport, @Nullable String sessionId,
            String body, OAuthCallerAuthentication auth) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            ServerRequest request = ServerRequest.create(postRequest(sessionId, body, auth),
                    List.of(new StringHttpMessageConverter()));
            HandlerFunction<ServerResponse> handler = transport.getRouterFunction().route(request).orElseThrow();
            return handler.handle(request);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static MockHttpServletRequest postRequest(@Nullable String sessionId, String body,
            OAuthCallerAuthentication auth) {
        MockHttpServletRequest servlet = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        servlet.setUserPrincipal(auth);
        servlet.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
        servlet.setContentType(MediaType.APPLICATION_JSON_VALUE);
        servlet.setContent(body.getBytes(StandardCharsets.UTF_8));
        if (sessionId != null) {
            servlet.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
        }
        return servlet;
    }
}
