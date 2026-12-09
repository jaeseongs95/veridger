// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpSchema;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import io.modelcontextprotocol.spec.McpStreamableServerTransport;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies authenticated OAuth MCP session recovery after restart or idle eviction while rejecting arbitrary or forged
 * session IDs, isolating distinct OAuth clients sharing an author, enforcing per-principal caps, and deduplicating
 * concurrent recovery of the same session ID.
 */
class BoundedTransportSessionRecoveryTest {

    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"oauth-client\",\"version\":\"1.0\"}}}";
    private static final String NOTIFICATION = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";
    private static final String SHARED_SECRET = "restart-persistent-test-secret-value";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    private final JacksonMcpJsonMapper mcpMapper = new JacksonMcpJsonMapper(rawMapper);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);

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
    @DisplayName("Server-issued OAuth session ID transparently recovers across server restart and is reused on subsequent calls")
    void serverIssuedSessionIdRecoversAcrossRestartAndReusesSession() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, 2L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        beforeRestart.useLiveFamilies("fam-live"::equals);

        String issuedSessionId = initializeSession(beforeRestart, caller);
        assertThat(issuedSessionId).contains(".");

        // Simulate server restart: brand-new transport instance with the same restart-persistent secret
        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, 2L, SHARED_SECRET);
        McpStreamableServerSession.Factory restartFactory = mockFactory();
        afterRestart.setSessionFactory(restartFactory);
        afterRestart.useLiveFamilies("fam-live"::equals);

        assertThat(sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value()).isEqualTo(202);
        assertThat(afterRestart.activeSessionCount()).isEqualTo(1);

        // Subsequent POST request and GET listening stream reuse the recovered session without invoking startSession again
        assertThat(sendPost(afterRestart, issuedSessionId, TOOLS_LIST, caller).statusCode().value()).isEqualTo(200);
        assertThat(sendGet(afterRestart, issuedSessionId, caller).statusCode().value()).isEqualTo(200);
        verify(restartFactory, times(1)).startSession(any());
    }

    @Test
    @DisplayName("Arbitrary, forged, or wrong-secret session IDs are never recovered and always return 404")
    void arbitraryAndForgedSessionIdsAreRejected() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider transport = newTransport(4L, 2L, SHARED_SECRET);
        McpStreamableServerSession.Factory factory = mockFactory();
        transport.setSessionFactory(factory);
        transport.useLiveFamilies("fam-live"::equals);

        // Client-invented IDs without valid server MAC
        assertThat(sendPost(transport, "arbitrary-session-id", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendPost(transport, "raw.not-a-valid-mac-tag", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendGet(transport, "arbitrary-session-id", caller).statusCode().value()).isEqualTo(404);

        // Session ID issued under a different server secret
        BoundedStreamableServerTransportProvider otherServer = newTransport(4L, 2L, "different-server-secret-value");
        otherServer.setSessionFactory(mockFactory());
        otherServer.useLiveFamilies("fam-live"::equals);
        String foreignId = initializeSession(otherServer, caller);

        assertThat(sendPost(transport, foreignId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
        assertThat(transport.activeSessionCount()).isZero();
        verify(factory, times(0)).startSession(any());
    }

    @Test
    @DisplayName("Distinct OAuth clients sharing the same AuthorId cannot access or recover each other's sessions")
    void crossClientSameAuthorRemainsIsolated() throws Exception {
        OAuthCallerAuthentication clientA = oauthAuth("oauth:shared-author", "client-a", "fam-a");
        OAuthCallerAuthentication clientB = oauthAuth("oauth:shared-author", "client-b", "fam-b");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, 2L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        beforeRestart.useLiveFamilies(ignored -> true);

        String sessionA = initializeSession(beforeRestart, clientA);

        // Live cross-client access -> 404
        assertThat(sendPost(beforeRestart, sessionA, NOTIFICATION, clientB).statusCode().value()).isEqualTo(404);

        // Post-restart recovery attempt by clientB using clientA's session ID -> 404
        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, 2L, SHARED_SECRET);
        afterRestart.setSessionFactory(mockFactory());
        afterRestart.useLiveFamilies(ignored -> true);
        assertThat(sendPost(afterRestart, sessionA, NOTIFICATION, clientB).statusCode().value()).isEqualTo(404);
        assertThat(afterRestart.activeSessionCount()).isZero();
    }

    @Test
    @DisplayName("Revoked OAuth token family is never recovered")
    void revokedFamilyIsNotRecovered() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:eeee3333ffff", "client-r", "fam-revoked");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, 2L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        beforeRestart.useLiveFamilies(ignored -> true);
        String issuedId = initializeSession(beforeRestart, caller);

        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, 2L, SHARED_SECRET);
        afterRestart.setSessionFactory(mockFactory());
        afterRestart.useLiveFamilies("fam-live"::equals);

        assertThat(sendPost(afterRestart, issuedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
        assertThat(afterRestart.activeSessionCount()).isZero();
    }

    @Test
    @DisplayName("Per-principal session cap prevents a single OAuth client from exhausting global maxSessions")
    void perPrincipalCapIsolatesOtherCallers() throws Exception {
        OAuthCallerAuthentication greedy = oauthAuth("oauth:greedy", "client-greedy", "fam-greedy");
        OAuthCallerAuthentication other = oauthAuth("oauth:other", "client-other", "fam-other");

        // Global maxSessions=2, maxSessionsPerPrincipal=1
        BoundedStreamableServerTransportProvider transport = newTransport(2L, 1L, SHARED_SECRET);
        transport.setSessionFactory(mockFactory());
        transport.useLiveFamilies(ignored -> true);

        String greedySession1 = initializeSession(transport, greedy);
        String greedySession2 = initializeSession(transport, greedy);
        assertThat(greedySession2).isNotEqualTo(greedySession1);
        // Greedy caller's second session reclaimed its own first idle session, leaving the second global slot free
        assertThat(transport.activeSessionCount()).isEqualTo(1);

        // Other caller can still initialize its own session without starvation
        String otherSession = initializeSession(transport, other);
        assertThat(otherSession).isNotBlank();
        assertThat(transport.activeSessionCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("Concurrent recovery of the same session ID deduplicates into a single startSession call without capacity false positives")
    void concurrentRecoveryOfSameSessionIdIsDeduplicated() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(1L, 1L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        beforeRestart.useLiveFamilies("fam-live"::equals);
        String issuedSessionId = initializeSession(beforeRestart, caller);

        // Tight capacity: maxSessions=1, maxSessionsPerPrincipal=1
        BoundedStreamableServerTransportProvider afterRestart = newTransport(1L, 1L, SHARED_SECRET);
        CountDownLatch enteredStartSession = new CountDownLatch(1);
        CountDownLatch releaseStartSession = new CountDownLatch(1);
        AtomicInteger startCalls = new AtomicInteger();
        McpStreamableServerSession.Factory slowFactory = mock(McpStreamableServerSession.Factory.class);
        when(slowFactory.startSession(any())).thenAnswer(inv -> {
            int n = startCalls.incrementAndGet();
            enteredStartSession.countDown();
            assertThat(releaseStartSession.await(5, TimeUnit.SECONDS)).isTrue();
            McpStreamableServerSession s = mockSession("recovered-" + n);
            return new McpStreamableServerSession.McpStreamableServerSessionInit(s, Mono.just(initResult()));
        });
        afterRestart.setSessionFactory(slowFactory);
        afterRestart.useLiveFamilies("fam-live"::equals);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Future<Integer> first = pool.submit(
                    () -> sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value());
            assertThat(enteredStartSession.await(5, TimeUnit.SECONDS)).isTrue();

            List<Future<Integer>> waiters = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                waiters.add(pool.submit(
                        () -> sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value()));
            }
            // Give waiting threads a moment to join inFlightRecoveries before releasing the leader
            Thread.sleep(50);
            releaseStartSession.countDown();

            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(202);
            for (Future<Integer> waiter : waiters) {
                assertThat(waiter.get(5, TimeUnit.SECONDS)).isEqualTo(202);
            }
            assertThat(startCalls.get()).isEqualTo(1);
            assertThat(afterRestart.activeSessionCount()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("Non-canonical Base64URL tag aliases decoding to the same MAC bytes are rejected")
    void rejectsNonCanonicalBase64UrlTagAliases() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, 2L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        beforeRestart.useLiveFamilies("fam-live"::equals);
        String issued = initializeSession(beforeRestart, caller);

        int dot = issued.lastIndexOf('.');
        String rawId = issued.substring(0, dot);
        String tag = issued.substring(dot + 1);
        assertThat(tag).hasSize(22);

        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        int lastIdx = alphabet.indexOf(tag.charAt(tag.length() - 1));
        assertThat(lastIdx).isGreaterThanOrEqualTo(0);
        char aliasLast = alphabet.charAt(lastIdx ^ 1);
        String nonCanonicalTag = tag.substring(0, tag.length() - 1) + aliasLast;
        assertThat(nonCanonicalTag).isNotEqualTo(tag);
        assertThat(Base64.getUrlDecoder().decode(nonCanonicalTag))
                .isEqualTo(Base64.getUrlDecoder().decode(tag));

        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, 2L, SHARED_SECRET);
        McpStreamableServerSession.Factory restartFactory = mockFactory();
        afterRestart.setSessionFactory(restartFactory);
        afterRestart.useLiveFamilies("fam-live"::equals);

        ServerResponse response = sendPost(afterRestart, rawId + "." + nonCanonicalTag, NOTIFICATION, caller);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(restartFactory, never()).startSession(any());
    }

    @Test
    @DisplayName("Blank secret generates a per-instance ephemeral MAC key instead of a static fallback")
    void blankSecretUsesEphemeralRandomKeyAcrossRestarts() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider first = newTransport(4L, 2L, "");
        first.setSessionFactory(mockFactory());
        first.useLiveFamilies("fam-live"::equals);
        String issued = initializeSession(first, caller);

        BoundedStreamableServerTransportProvider second = newTransport(4L, 2L, "");
        McpStreamableServerSession.Factory secondFactory = mockFactory();
        second.setSessionFactory(secondFactory);
        second.useLiveFamilies("fam-live"::equals);

        ServerResponse response = sendPost(second, issued, NOTIFICATION, caller);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(secondFactory, never()).startSession(any());
    }

    @Test
    @DisplayName("Idle-evicted OAuth session transparently recovers on the next POST request")
    void idleEvictedOAuthSessionRecoversOnNextPost() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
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

        BoundedStreamableServerTransportProvider transport = new BoundedStreamableServerTransportProvider(
                mcpMapper, "/mcp", false, null, Duration.ofMinutes(5), 4L, 2L, SHARED_SECRET, mutableClock);
        transports.add(transport);
        McpStreamableServerSession.Factory factory = mockFactory();
        transport.setSessionFactory(factory);
        transport.useLiveFamilies("fam-live"::equals);

        String issued = initializeSession(transport, caller);
        verify(factory, times(1)).startSession(any());

        now.set(now.get().plus(Duration.ofMinutes(6)));
        transport.evictIdleSessions();

        ServerResponse recovered = sendPost(transport, issued, NOTIFICATION, caller);
        assertThat(recovered.statusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(factory, times(2)).startSession(any());
    }

    @Test
    @DisplayName("DELETE /mcp never recovers a missing or post-restart session and returns 404")
    void deleteDoesNotRecoverRestartedSession() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, 2L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        beforeRestart.useLiveFamilies("fam-live"::equals);
        String issued = initializeSession(beforeRestart, caller);

        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, 2L, SHARED_SECRET);
        McpStreamableServerSession.Factory restartFactory = mockFactory();
        afterRestart.setSessionFactory(restartFactory);
        afterRestart.useLiveFamilies("fam-live"::equals);

        ServerResponse response = sendDelete(afterRestart, issued, caller);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(restartFactory, never()).startSession(any());
    }

    @Test
    @DisplayName("DEBUG logs and SseSessionTransport exceptions redact raw session IDs")
    void debugLogsAndSseTransportExceptionsRedactRawSessionId() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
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

        BoundedStreamableServerTransportProvider transport = new BoundedStreamableServerTransportProvider(
                mcpMapper, "/mcp", false, null, Duration.ofMinutes(5), 4L, 2L, SHARED_SECRET, mutableClock);
        transports.add(transport);

        String rawInternalId = "secret-session-token-1234567890abcdef";
        AtomicReference<McpStreamableServerTransport> capturedSseTransport = new AtomicReference<>();
        McpStreamableServerSession session = mockSession(rawInternalId);
        when(session.listeningStream(any())).thenAnswer(inv -> {
            capturedSseTransport.set(inv.getArgument(0));
            return mock(McpStreamableServerSession.McpStreamableServerSessionStream.class);
        });
        McpStreamableServerSession.Factory factory = mock(McpStreamableServerSession.Factory.class);
        when(factory.startSession(any())).thenReturn(
                new McpStreamableServerSession.McpStreamableServerSessionInit(session, Mono.just(initResult())));
        transport.setSessionFactory(factory);
        transport.useLiveFamilies("fam-live"::equals);

        Logger transportLogger = (Logger) LoggerFactory.getLogger(BoundedStreamableServerTransportProvider.class);
        Level previousLevel = transportLogger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        transportLogger.addAppender(appender);
        transportLogger.setLevel(Level.DEBUG);
        try {
            String issued = initializeSession(transport, caller);

            ServerResponse getResponse = sendGet(transport, issued, caller);
            assertThat(getResponse.statusCode()).isEqualTo(HttpStatus.OK);
            MockHttpServletRequest mockReq = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
            mockReq.setAsyncSupported(true);
            getResponse.writeTo(mockReq, new MockHttpServletResponse(),
                    new ServerResponse.Context() {
                        @Override
                        public List<org.springframework.http.converter.HttpMessageConverter<?>> messageConverters() {
                            return List.of(new StringHttpMessageConverter());
                        }
                    });

            McpStreamableServerTransport sseTransport = capturedSseTransport.get();
            assertThat(sseTransport).isNotNull();
            sseTransport.close();

            McpSchema.JSONRPCNotification notification = new McpSchema.JSONRPCNotification(
                    McpSchema.JSONRPC_VERSION, "notifications/test", null);
            assertThatThrownBy(() -> sseTransport.sendMessage(notification).block())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining(BoundedStreamableServerTransportProvider.redactSessionId(issued))
                    .hasMessageNotContaining(issued);

            now.set(now.get().plus(Duration.ofMinutes(6)));
            transport.evictIdleSessions();

            List<String> messages = appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .toList();
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                    .contains("evicting idle MCP session")
                    .contains(BoundedStreamableServerTransportProvider.redactSessionId(rawInternalId)));
            assertThat(messages).noneSatisfy(msg -> assertThat(msg).contains(rawInternalId));
            assertThat(messages).noneSatisfy(msg -> assertThat(msg).contains(issued));
        } finally {
            transportLogger.detachAppender(appender);
            transportLogger.setLevel(previousLevel);
        }
    }

    private BoundedStreamableServerTransportProvider newTransport(long maxSessions, long maxPerPrincipal,
            String secret) {
        BoundedStreamableServerTransportProvider instance = new BoundedStreamableServerTransportProvider(
                mcpMapper, "/mcp", false, null, Duration.ofMinutes(5), maxSessions, maxPerPrincipal, secret, clock);
        transports.add(instance);
        return instance;
    }

    private String initializeSession(BoundedStreamableServerTransportProvider target, OAuthCallerAuthentication auth)
            throws Exception {
        ServerResponse response = sendPost(target, null, INITIALIZE, auth);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        String sessionId = response.headers().getFirst(HttpHeaders.MCP_SESSION_ID);
        assertThat(sessionId).isNotBlank();
        return sessionId;
    }

    private ServerResponse sendPost(BoundedStreamableServerTransportProvider target, String sessionId, String body,
            OAuthCallerAuthentication auth) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
            request.setUserPrincipal(auth);
            request.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
            if (sessionId != null) {
                request.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
            }
            request.setContentType(MediaType.APPLICATION_JSON_VALUE);
            request.setContent(body.getBytes(StandardCharsets.UTF_8));
            ServerRequest serverRequest = ServerRequest.create(request, List.of(new StringHttpMessageConverter()));
            HandlerFunction<ServerResponse> handler = target.getRouterFunction().route(serverRequest).orElseThrow();
            return handler.handle(serverRequest);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private ServerResponse sendGet(BoundedStreamableServerTransportProvider target, String sessionId,
            OAuthCallerAuthentication auth) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
            request.setUserPrincipal(auth);
            request.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
            request.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
            ServerRequest serverRequest = ServerRequest.create(request, List.of(new StringHttpMessageConverter()));
            HandlerFunction<ServerResponse> handler = target.getRouterFunction().route(serverRequest).orElseThrow();
            return handler.handle(serverRequest);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private ServerResponse sendDelete(BoundedStreamableServerTransportProvider target, String sessionId,
            OAuthCallerAuthentication auth) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
            request.setUserPrincipal(auth);
            request.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
            ServerRequest serverRequest = ServerRequest.create(request, List.of(new StringHttpMessageConverter()));
            HandlerFunction<ServerResponse> handler = target.getRouterFunction().route(serverRequest).orElseThrow();
            return handler.handle(serverRequest);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static OAuthCallerAuthentication oauthAuth(String author, String clientId, String familyId) {
        return new OAuthCallerAuthentication(new AuthenticatedOAuthCaller(
                AuthorId.of(author), clientId, familyId, "mcp:tools"));
    }

    private static McpStreamableServerSession.Factory mockFactory() {
        AtomicInteger counter = new AtomicInteger();
        McpStreamableServerSession.Factory factory = mock(McpStreamableServerSession.Factory.class);
        when(factory.startSession(any())).thenAnswer(inv -> {
            McpStreamableServerSession s = mockSession("internal-" + counter.incrementAndGet());
            return new McpStreamableServerSession.McpStreamableServerSessionInit(s, Mono.just(initResult()));
        });
        return factory;
    }

    private static McpStreamableServerSession mockSession(String id) {
        McpStreamableServerSession session = mock(McpStreamableServerSession.class);
        when(session.getId()).thenReturn(id);
        when(session.accept(any(McpSchema.JSONRPCNotification.class))).thenReturn(Mono.empty());
        when(session.closeGracefully()).thenReturn(Mono.empty());
        return session;
    }

    private static McpSchema.InitializeResult initResult() {
        return mock(McpSchema.InitializeResult.class);
    }
}
