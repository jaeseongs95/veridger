// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import io.modelcontextprotocol.spec.McpStreamableServerTransport;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthSettingService;
import org.veridger.application.oauth.OAuthSettingService.EffectiveSetting;
import org.veridger.application.oauth.OAuthTokenPolicyService;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OAuthTokenLifetimes;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
import org.veridger.mcp.support.TestMcpProperties;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies authenticated OAuth MCP session recovery after restart or idle eviction while rejecting arbitrary or forged
 * session IDs, isolating distinct OAuth clients sharing an author, enforcing per-principal caps, and deduplicating
 * concurrent recovery of the same session ID.
 */
@VeridgerKind("UNIT")
@Isolated("captures the shared log of the bounded transport, which the other transport tests write to")
class BoundedTransportSessionRecoveryTest {

    private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\","
            + "\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
            + "\"clientInfo\":{\"name\":\"oauth-client\",\"version\":\"1.0\"}}}";
    private static final String NOTIFICATION = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    private static final String TOOLS_LIST = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}";
    private static final String SHARED_SECRET = "restart-persistent-test-secret-value";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    @RegisterExtension
    private final TransportFixture fixture = new TransportFixture(rawMapper);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);

    @AfterEach
    void clearCaller() {
        SecurityContextHolder.clearContext();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6698")
    @Test
    @DisplayName("Server-issued OAuth session ID transparently recovers across server restart and is reused on subsequent calls")
    void serverIssuedSessionIdRecoversAcrossRestartAndReusesSession() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(beforeRestart, "fam-live"::equals);

        String issuedSessionId = initializeSession(beforeRestart, caller);
        assertThat(issuedSessionId).contains(".");

        // Simulate server restart: brand-new transport instance with the same restart-persistent secret
        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, SHARED_SECRET);
        McpStreamableServerSession.Factory restartFactory = mockFactory();
        afterRestart.setSessionFactory(restartFactory);
        fixture.liveFamilies(afterRestart, "fam-live"::equals);

        assertThat(sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value()).isEqualTo(202);
        assertThat(afterRestart.activeSessionCount()).isEqualTo(1);

        // Subsequent POST request and GET listening stream reuse the recovered session without invoking startSession again
        assertThat(sendPost(afterRestart, issuedSessionId, TOOLS_LIST, caller).statusCode().value()).isEqualTo(200);
        assertThat(sendGet(afterRestart, issuedSessionId, caller).statusCode().value()).isEqualTo(200);
        verify(restartFactory, times(1)).startSession(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6699")
    @Test
    @DisplayName("Arbitrary, forged, malformed, or wrong-secret session IDs are never recovered and always return 404")
    void arbitraryAndForgedSessionIdsAreRejected() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider transport = newTransport(4L, SHARED_SECRET);
        McpStreamableServerSession.Factory factory = mockFactory();
        transport.setSessionFactory(factory);
        fixture.liveFamilies(transport, "fam-live"::equals);

        // Client-invented and structurally invalid IDs (missing/edge dot, non-printable ASCII, >128 chars)
        assertThat(sendPost(transport, "arbitrary-session-id", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendPost(transport, ".leading-dot-tag", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendPost(transport, "trailing-dot.", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendPost(transport, "raw with space.tag", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendPost(transport, "raw\u007f.tag", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendPost(transport, "a".repeat(120) + ".0123456789", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendPost(transport, "raw.not-a-valid-mac-tag", NOTIFICATION, caller).statusCode().value())
                .isEqualTo(404);
        assertThat(sendGet(transport, "arbitrary-session-id", caller).statusCode().value()).isEqualTo(404);

        // Session ID issued under a different server secret
        BoundedStreamableServerTransportProvider otherServer = newTransport(4L, "different-server-secret-value");
        otherServer.setSessionFactory(mockFactory());
        fixture.liveFamilies(otherServer, "fam-live"::equals);
        String foreignId = initializeSession(otherServer, caller);

        assertThat(sendPost(transport, foreignId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
        assertThat(transport.activeSessionCount()).isZero();
        verify(factory, times(0)).startSession(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6700")
    @Test
    @DisplayName("Distinct OAuth clients sharing the same AuthorId cannot access or recover each other's sessions")
    void crossClientSameAuthorRemainsIsolated() throws Exception {
        OAuthCallerAuthentication clientA = oauthAuth("oauth:shared-author", "client-a", "fam-a");
        OAuthCallerAuthentication clientB = oauthAuth("oauth:shared-author", "client-b", "fam-b");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(beforeRestart, ignored -> true);

        String sessionA = initializeSession(beforeRestart, clientA);

        // Live cross-client access -> 404
        assertThat(sendPost(beforeRestart, sessionA, NOTIFICATION, clientB).statusCode().value()).isEqualTo(404);

        // Post-restart recovery attempt by clientB using clientA's session ID -> 404
        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, SHARED_SECRET);
        afterRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(afterRestart, ignored -> true);
        assertThat(sendPost(afterRestart, sessionA, NOTIFICATION, clientB).statusCode().value()).isEqualTo(404);
        assertThat(afterRestart.activeSessionCount()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6701")
    @Test
    @DisplayName("Revoked OAuth token family is never recovered")
    void revokedFamilyIsNotRecovered() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:eeee3333ffff", "client-r", "fam-revoked");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(beforeRestart, ignored -> true);
        String issuedId = initializeSession(beforeRestart, caller);

        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, SHARED_SECRET);
        afterRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(afterRestart, "fam-live"::equals);

        assertThat(sendPost(afterRestart, issuedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
        assertThat(afterRestart.activeSessionCount()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6702")
    @Test
    @DisplayName("Per-principal session cap prevents a single OAuth client from exhausting global maxSessions")
    void perPrincipalCapIsolatesOtherCallers() throws Exception {
        OAuthCallerAuthentication greedy = oauthAuth("oauth:greedy", "client-greedy", "fam-greedy");
        OAuthCallerAuthentication other = oauthAuth("oauth:other", "client-other", "fam-other");

        // Global maxSessions=2, maxSessionsPerPrincipal=1
        BoundedStreamableServerTransportProvider transport = newTransport(2L, SHARED_SECRET);
        transport.setSessionFactory(mockFactory());
        fixture.liveFamilies(transport, ignored -> true);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6703")
    @Test
    @DisplayName("Concurrent recovery of the same session ID deduplicates into a single startSession call for both POST and GET followers")
    void concurrentRecoveryOfSameSessionIdIsDeduplicated() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(1L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(beforeRestart, "fam-live"::equals);
        String issuedSessionId = initializeSession(beforeRestart, caller);

        // Tight capacity: maxSessions=1, maxSessionsPerPrincipal=1
        BoundedStreamableServerTransportProvider afterRestart = newTransport(1L, SHARED_SECRET);
        CountDownLatch enteredStartSession = new CountDownLatch(1);
        CountDownLatch releaseStartSession = new CountDownLatch(1);
        AtomicInteger startCalls = new AtomicInteger();
        McpStreamableServerSession.Factory slowFactory = mock(McpStreamableServerSession.Factory.class);
        when(slowFactory.startSession(any())).thenAnswer(_ -> {
            int n = startCalls.incrementAndGet();
            enteredStartSession.countDown();
            assertThat(releaseStartSession.await(5, TimeUnit.SECONDS)).isTrue();
            McpStreamableServerSession s = mockSession("recovered-" + n);
            return new McpStreamableServerSession.McpStreamableServerSessionInit(s, Mono.just(initResult()));
        });
        CountDownLatch allCheckedFamily = new CountDownLatch(3);
        afterRestart.setSessionFactory(slowFactory);
        fixture.liveFamilies(afterRestart, fam -> {
            allCheckedFamily.countDown();
            return "fam-live".equals(fam);
        });

        List<Thread> followerThreads = new CopyOnWriteArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            try {
                Future<Integer> first = pool.submit(
                        () -> sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value());
                assertThat(enteredStartSession.await(5, TimeUnit.SECONDS)).isTrue();

                Future<Integer> postFollower = pool.submit(() -> {
                    followerThreads.add(Thread.currentThread());
                    return sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value();
                });
                Future<Integer> getFollower = pool.submit(() -> {
                    followerThreads.add(Thread.currentThread());
                    return sendGet(afterRestart, issuedSessionId, caller).statusCode().value();
                });

                assertThat(allCheckedFamily.await(5, TimeUnit.SECONDS)).isTrue();
                awaitThreadsParked(followerThreads);
                releaseStartSession.countDown();

                assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(202);
                assertThat(postFollower.get(5, TimeUnit.SECONDS)).isEqualTo(202);
                assertThat(getFollower.get(5, TimeUnit.SECONDS)).isEqualTo(200);
                assertThat(startCalls.get()).isEqualTo(1);
                assertThat(afterRestart.activeSessionCount()).isEqualTo(1);
            } finally {
                releaseStartSession.countDown();
                pool.shutdownNow();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6704")
    @Test
    @DisplayName("Concurrent recovery leader failure releases capacity reservations and wakes followers cleanly with 404")
    void concurrentRecoveryLeaderFailureReleasesReservationsAndWakesFollowers() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(1L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(beforeRestart, "fam-live"::equals);
        String issuedSessionId = initializeSession(beforeRestart, caller);

        BoundedStreamableServerTransportProvider afterRestart = newTransport(1L, SHARED_SECRET);
        CountDownLatch enteredStartSession = new CountDownLatch(1);
        CountDownLatch releaseFailure = new CountDownLatch(1);
        AtomicBoolean shouldFail = new AtomicBoolean(true);
        McpStreamableServerSession.Factory flakyFactory = mock(McpStreamableServerSession.Factory.class);
        when(flakyFactory.startSession(any())).thenAnswer(_ -> {
            if (shouldFail.get()) {
                enteredStartSession.countDown();
                assertThat(releaseFailure.await(5, TimeUnit.SECONDS)).isTrue();
                throw McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR).message("backend down").build();
            }
            McpStreamableServerSession s = mockSession("recovered-after-retry");
            return new McpStreamableServerSession.McpStreamableServerSessionInit(s, Mono.just(initResult()));
        });
        CountDownLatch bothCheckedFamily = new CountDownLatch(2);
        afterRestart.setSessionFactory(flakyFactory);
        fixture.liveFamilies(afterRestart, fam -> {
            bothCheckedFamily.countDown();
            return "fam-live".equals(fam);
        });

        List<Thread> followerThreads = new CopyOnWriteArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            try {
                Future<Integer> leader = pool.submit(
                        () -> sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value());
                assertThat(enteredStartSession.await(5, TimeUnit.SECONDS)).isTrue();

                Future<Integer> follower = pool.submit(() -> {
                    followerThreads.add(Thread.currentThread());
                    return sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value();
                });
                assertThat(bothCheckedFamily.await(5, TimeUnit.SECONDS)).isTrue();
                awaitThreadsParked(followerThreads);
                releaseFailure.countDown();

                assertThat(leader.get(5, TimeUnit.SECONDS)).isEqualTo(404);
                assertThat(follower.get(5, TimeUnit.SECONDS)).isEqualTo(404);
                assertThat(afterRestart.activeSessionCount()).isZero();
            } finally {
                releaseFailure.countDown();
                pool.shutdownNow();
            }
        }

        // Because pendingAdmissions and pendingByPrincipal were released, a retry succeeds under maxSessions=1
        shouldFail.set(false);
        assertThat(sendPost(afterRestart, issuedSessionId, NOTIFICATION, caller).statusCode().value()).isEqualTo(202);
        assertThat(afterRestart.activeSessionCount()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6705")
    @Test
    @DisplayName("Recovery fails closed on missing factory, shutdown, or liveFamilies exception, and closes sessions created mid-shutdown")
    void recoveryFailsClosedOnMissingFactoryLiveCheckExceptionOrShutdownRace() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider issuer = newTransport(2L, SHARED_SECRET);
        issuer.setSessionFactory(mockFactory());
        fixture.liveFamilies(issuer, "fam-live"::equals);
        String issuedId = initializeSession(issuer, caller);

        // 1. Missing sessionFactory -> 404
        BoundedStreamableServerTransportProvider noFactory = newTransport(2L, SHARED_SECRET);
        fixture.liveFamilies(noFactory, "fam-live"::equals);
        assertThat(sendPost(noFactory, issuedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);

        // 2. liveFamilies predicate throws RuntimeException -> fails closed with 404
        BoundedStreamableServerTransportProvider failingFamilyCheck = newTransport(2L, SHARED_SECRET);
        failingFamilyCheck.setSessionFactory(mockFactory());
        fixture.liveFamilies(failingFamilyCheck, _ -> {
            throw new IllegalStateException("database unavailable");
        });
        assertThat(sendPost(failingFamilyCheck, issuedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);

        // 3. Shutdown occurring while recovery startSession is in flight closes the duplicate recovered session
        BoundedStreamableServerTransportProvider shuttingDownMidRecovery = newTransport(2L, SHARED_SECRET);
        CountDownLatch inStart = new CountDownLatch(1);
        CountDownLatch allowFinish = new CountDownLatch(1);
        McpStreamableServerSession orphanSession = mockSession("orphan-on-shutdown");
        McpStreamableServerSession.Factory midShutdownFactory = mock(McpStreamableServerSession.Factory.class);
        when(midShutdownFactory.startSession(any())).thenAnswer(_ -> {
            inStart.countDown();
            assertThat(allowFinish.await(5, TimeUnit.SECONDS)).isTrue();
            return new McpStreamableServerSession.McpStreamableServerSessionInit(orphanSession, Mono.just(initResult()));
        });
        shuttingDownMidRecovery.setSessionFactory(midShutdownFactory);
        fixture.liveFamilies(shuttingDownMidRecovery, "fam-live"::equals);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> recovering = pool.submit(
                    () -> sendPost(shuttingDownMidRecovery, issuedId, NOTIFICATION, caller).statusCode().value());
            assertThat(inStart.await(5, TimeUnit.SECONDS)).isTrue();
            shuttingDownMidRecovery.closeGracefully().block();
            allowFinish.countDown();

            assertThat(recovering.get(5, TimeUnit.SECONDS)).isEqualTo(404);
            assertThat(shuttingDownMidRecovery.activeSessionCount()).isZero();
            verify(orphanSession).closeGracefully();
        } finally {
            pool.shutdownNow();
        }

        // Subsequent initialize after shutdown returns 503
        assertThat(sendPost(shuttingDownMidRecovery, null, INITIALIZE, caller).statusCode().value()).isEqualTo(503);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6706")
    @Test
    @DisplayName("Recovery and initialize enforce per-principal and global capacity eviction and reject when all sessions are busy in-flight")
    void recoveryAndInitializeEnforcePerPrincipalAndGlobalCapacity() throws Exception {
        OAuthCallerAuthentication callerA = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-a");
        OAuthCallerAuthentication callerB = oauthAuth("oauth:bbbb2222cccc", "client-b", "fam-b");

        BoundedStreamableServerTransportProvider issuer = newTransport(6L, SHARED_SECRET);
        issuer.setSessionFactory(mockFactory());
        fixture.liveFamilies(issuer, ignored -> true);
        String issuedA1 = initializeSession(issuer, callerA);
        String issuedA2 = initializeSession(issuer, callerA);
        String issuedA3 = initializeSession(issuer, callerA);
        String issuedB1 = initializeSession(issuer, callerB);

        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
        Clock mutableClock = mutableClock(now);

        // Case 1: Per-principal eviction during recovery (maxSessions=4, maxSessionsPerPrincipal=2)
        BoundedStreamableServerTransportProvider perPrincipalTarget = fixture.create(false, null,
                Duration.ofMinutes(5), 4L, SHARED_SECRET, mutableClock);
        perPrincipalTarget.setSessionFactory(mockFactory());
        fixture.liveFamilies(perPrincipalTarget, ignored -> true);

        assertThat(sendPost(perPrincipalTarget, issuedA1, NOTIFICATION, callerA).statusCode().value()).isEqualTo(202);
        now.set(now.get().plusSeconds(10));
        assertThat(sendPost(perPrincipalTarget, issuedA2, NOTIFICATION, callerA).statusCode().value()).isEqualTo(202);
        assertThat(perPrincipalTarget.activeSessionCount()).isEqualTo(2);

        // Recovering 3rd session for callerA evicts oldest idle session (issuedA1) and keeps count at 2
        now.set(now.get().plusSeconds(10));
        assertThat(sendGet(perPrincipalTarget, issuedA3, callerA).statusCode().value()).isEqualTo(200);
        assertThat(perPrincipalTarget.activeSessionCount()).isEqualTo(2);
        // with a family that is not live any more the evicted session is not recovered by the request that looks for it
        fixture.liveFamilies(perPrincipalTarget, _ -> false);
        assertThat(sendPost(perPrincipalTarget, issuedA2, NOTIFICATION, callerA).statusCode().value()).isEqualTo(202);
        assertThat(sendPost(perPrincipalTarget, issuedA1, NOTIFICATION, callerA).statusCode().value()).isEqualTo(404);

        // Case 2: Global capacity eviction during recovery (maxSessions=1, maxSessionsPerPrincipal=1)
        BoundedStreamableServerTransportProvider globalTarget = fixture.create(false, null,
                Duration.ofMinutes(5), 1L, SHARED_SECRET, mutableClock);
        CountDownLatch inAccept = new CountDownLatch(1);
        Sinks.Empty<Void> releaseAccept = Sinks.empty();
        McpStreamableServerSession busySession = mock(McpStreamableServerSession.class);
        when(busySession.getId()).thenReturn("busy-1");
        when(busySession.closeGracefully()).thenReturn(Mono.empty());
        when(busySession.accept(any(McpSchema.JSONRPCNotification.class))).thenAnswer(
                _ -> Mono.fromRunnable(inAccept::countDown).then(releaseAccept.asMono()));
        McpStreamableServerSession.Factory busyFactory = mock(McpStreamableServerSession.Factory.class);
        when(busyFactory.startSession(any())).thenReturn(
                new McpStreamableServerSession.McpStreamableServerSessionInit(busySession, Mono.just(initResult())));
        globalTarget.setSessionFactory(busyFactory);
        fixture.liveFamilies(globalTarget, ignored -> true);

        // callerA recovers issuedA1 first
        assertThat(sendGet(globalTarget, issuedA1, callerA).statusCode().value()).isEqualTo(200);

        // Hold issuedA1 busy in-flight (inFlight == 1)
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Integer> busyPost = pool.submit(
                    () -> sendPost(globalTarget, issuedA1, NOTIFICATION, callerA).statusCode().value());
            assertThat(inAccept.await(5, TimeUnit.SECONDS)).isTrue();

            // Same-principal recovery while inFlight == 1 cannot evict -> 404 (session_recovery_capacity_full)
            assertThat(sendPost(globalTarget, issuedA2, NOTIFICATION, callerA).statusCode().value()).isEqualTo(404);
            // Same-principal initialize while inFlight == 1 cannot evict -> 503
            assertThat(sendPost(globalTarget, null, INITIALIZE, callerA).statusCode().value()).isEqualTo(503);
            // Cross-principal recovery while global slot is busy inFlight == 1 cannot evict -> 404
            assertThat(sendPost(globalTarget, issuedB1, NOTIFICATION, callerB).statusCode().value()).isEqualTo(404);

            releaseAccept.emitEmpty(Sinks.EmitFailureHandler.FAIL_FAST);
            assertThat(busyPost.get(5, TimeUnit.SECONDS)).isEqualTo(202);
        } finally {
            pool.shutdownNow();
        }

        // Once callerA's session has been idle past sessionIdleTimeout, callerB's recovery reclaims global capacity -> 200
        now.set(now.get().plus(Duration.ofMinutes(6)));
        assertThat(sendGet(globalTarget, issuedB1, callerB).statusCode().value()).isEqualTo(200);
        assertThat(globalTarget.activeSessionCount()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6707")
    @Test
    @DisplayName("Session ID redaction, null secret ephemeral key, servlet getUserPrincipal fallback, OAuth init failure cleanup, and the family check with the existing-token lifetime of the OAuth policy, refused when OAuth is off")
    void constructorBoundsServletPrincipalFallbackAndOAuthTokenHook() throws Exception {
        assertThat(BoundedStreamableServerTransportProvider.redactSessionId(null)).isEqualTo("<empty>");
        assertThat(BoundedStreamableServerTransportProvider.redactSessionId("   ")).isEqualTo("<empty>");

        // Null secret creates ephemeral key per instance
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");
        BoundedStreamableServerTransportProvider nullSecret1 = newTransport(2L, null);
        nullSecret1.setSessionFactory(mockFactory());
        fixture.liveFamilies(nullSecret1, "fam-live"::equals);
        String issued = initializeSession(nullSecret1, caller);

        BoundedStreamableServerTransportProvider nullSecret2 = newTransport(2L, null);
        nullSecret2.setSessionFactory(mockFactory());
        fixture.liveFamilies(nullSecret2, "fam-live"::equals);
        assertThat(sendPost(nullSecret2, issued, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);

        // Servlet request.getUserPrincipal() fallback when SecurityContextHolder is empty
        SecurityContextHolder.clearContext();
        ServerRequest sr = ServerRequest.create(postRequest(issued, NOTIFICATION, caller),
                List.of(new StringHttpMessageConverter()));
        HandlerFunction<ServerResponse> route = nullSecret1.getRouterFunction().route(sr).orElseThrow();
        assertThat(route.handle(sr).statusCode().value()).isEqualTo(202);

        // OAuth initialize failure cleans up pendingByPrincipal reservation
        BoundedStreamableServerTransportProvider failingInit = newTransport(2L, SHARED_SECRET);
        McpStreamableServerSession.Factory brokenFactory = mock(McpStreamableServerSession.Factory.class);
        when(brokenFactory.startSession(any()))
                .thenThrow(McpError.builder(McpSchema.ErrorCodes.INVALID_PARAMS).message("bad init").build())
                .thenAnswer(_ -> new McpStreamableServerSession.McpStreamableServerSessionInit(
                        mockSession("ok-after-fail"), Mono.just(initResult())));
        failingInit.setSessionFactory(brokenFactory);
        assertThat(sendPost(failingInit, null, INITIALIZE, caller).statusCode().value()).isEqualTo(400);
        // Second attempt succeeds under maxSessionsPerPrincipal=1 because reservation was decremented
        assertThat(initializeSession(failingInit, caller)).isNotBlank();

        // The family check of a recovery is isFamilyLive with OAuthEndpointPolicy.existingTokenRetentionWindow()
        LedgerMcpProperties props = new LedgerMcpProperties(
                "0123456789abcdef", List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30),
                new LedgerMcpProperties.OAuth(true, "https://mcp.example.com/mcp", "https://admin.example.com",
                        Path.of("keys"), false, 100, Duration.ofMinutes(15), Duration.ofDays(30),
                        Duration.ofMinutes(15), Duration.ofDays(7)));
        OAuthTokenService tokenService = mock(OAuthTokenService.class);
        when(tokenService.isFamilyLive(any(), any())).thenReturn(true);
        OAuthSettingService settingsOn = mock(OAuthSettingService.class);
        when(settingsOn.resolveEffective(any())).thenReturn(new EffectiveSetting(OAuthOperationalState.ON, false, 100,
                Duration.ofDays(7), List.of(), null, null));
        OAuthEndpointPolicy enabledEndpointPolicy = new OAuthEndpointPolicy(props, noStreamableSettings(),
                mock(OAuthTokenPolicyService.class), clock, settingsOn);

        BoundedStreamableServerTransportProvider withPolicy = transportWith(tokenService, enabledEndpointPolicy);
        withPolicy.setSessionFactory(mockFactory());
        String signedId = initializeSession(withPolicy, caller);

        BoundedStreamableServerTransportProvider restartedWithPolicy = transportWith(tokenService,
                enabledEndpointPolicy);
        restartedWithPolicy.setSessionFactory(mockFactory());
        assertThat(sendPost(restartedWithPolicy, signedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(202);
        verify(tokenService).isFamilyLive("fam-live", OAuthTokenLifetimes.MAX_ACCESS);
        verifyNoMoreInteractions(tokenService);

        // With OAuth off in the settings no family is live: the recovery is refused without asking the token service
        OAuthEndpointPolicy disabledEndpointPolicy = new OAuthEndpointPolicy(new LedgerMcpProperties(
                "0123456789abcdef", List.of("127.0.0.1"), List.of(), DataSize.ofMegabytes(1),
                Duration.ofSeconds(5), Duration.ofMinutes(30), 100L, Duration.ofSeconds(30),
                TestMcpProperties.oauthOff()), noStreamableSettings(), mock(OAuthTokenPolicyService.class), clock,
                settingsOn);
        BoundedStreamableServerTransportProvider restartedOff = transportWith(tokenService, disabledEndpointPolicy);
        restartedOff.setSessionFactory(mockFactory());
        assertThat(sendPost(restartedOff, signedId, NOTIFICATION, caller).statusCode().value()).isEqualTo(404);
        verifyNoMoreInteractions(tokenService);
    }

    /** Creates a transport for 2 sessions whose family check is the given token service and OAuth policy. */
    private BoundedStreamableServerTransportProvider transportWith(OAuthTokenService tokenService,
            OAuthEndpointPolicy endpointPolicy) {
        return fixture.closedAfterTest(new BoundedStreamableServerTransportProvider(rawMapper,
                TransportFixture.streamable(false, null),
                TransportFixture.settings(SHARED_SECRET, Duration.ofMinutes(5), 2L), clock, tokenService,
                endpointPolicy, new SecureRandom()));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6708")
    @Test
    @DisplayName("Non-canonical Base64URL tag aliases decoding to the same MAC bytes are rejected")
    void rejectsNonCanonicalBase64UrlTagAliases() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(beforeRestart, "fam-live"::equals);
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

        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, SHARED_SECRET);
        McpStreamableServerSession.Factory restartFactory = mockFactory();
        afterRestart.setSessionFactory(restartFactory);
        fixture.liveFamilies(afterRestart, "fam-live"::equals);

        ServerResponse response = sendPost(afterRestart, rawId + "." + nonCanonicalTag, NOTIFICATION, caller);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(restartFactory, never()).startSession(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6709")
    @Test
    @DisplayName("Blank secret generates a per-instance ephemeral MAC key instead of a static fallback")
    void blankSecretUsesEphemeralRandomKeyAcrossRestarts() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider first = newTransport(4L, "");
        first.setSessionFactory(mockFactory());
        fixture.liveFamilies(first, "fam-live"::equals);
        String issued = initializeSession(first, caller);

        BoundedStreamableServerTransportProvider second = newTransport(4L, "");
        McpStreamableServerSession.Factory secondFactory = mockFactory();
        second.setSessionFactory(secondFactory);
        fixture.liveFamilies(second, "fam-live"::equals);

        ServerResponse response = sendPost(second, issued, NOTIFICATION, caller);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(secondFactory, never()).startSession(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6710")
    @Test
    @DisplayName("Idle-evicted OAuth session transparently recovers on the next POST request")
    void idleEvictedOAuthSessionRecoversOnNextPost() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
        Clock mutableClock = mutableClock(now);

        BoundedStreamableServerTransportProvider transport = fixture.create(false, null,
                Duration.ofMinutes(5), 4L, SHARED_SECRET, mutableClock);
        McpStreamableServerSession.Factory factory = mockFactory();
        transport.setSessionFactory(factory);
        fixture.liveFamilies(transport, "fam-live"::equals);

        String issued = initializeSession(transport, caller);
        verify(factory, times(1)).startSession(any());

        now.set(now.get().plus(Duration.ofMinutes(6)));
        transport.evictIdleSessions();

        ServerResponse recovered = sendPost(transport, issued, NOTIFICATION, caller);
        assertThat(recovered.statusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(factory, times(2)).startSession(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6711")
    @Test
    @DisplayName("DELETE /mcp never recovers a missing or post-restart session and returns 404")
    void deleteDoesNotRecoverRestartedSession() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");

        BoundedStreamableServerTransportProvider beforeRestart = newTransport(4L, SHARED_SECRET);
        beforeRestart.setSessionFactory(mockFactory());
        fixture.liveFamilies(beforeRestart, "fam-live"::equals);
        String issued = initializeSession(beforeRestart, caller);

        BoundedStreamableServerTransportProvider afterRestart = newTransport(4L, SHARED_SECRET);
        McpStreamableServerSession.Factory restartFactory = mockFactory();
        afterRestart.setSessionFactory(restartFactory);
        fixture.liveFamilies(afterRestart, "fam-live"::equals);

        ServerResponse response = sendDelete(afterRestart, issued, caller);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verify(restartFactory, never()).startSession(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6712")
    @Test
    @DisplayName("DEBUG logs and SseSessionTransport exceptions redact raw session IDs")
    void debugLogsAndSseTransportExceptionsRedactRawSessionId() throws Exception {
        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
        Clock mutableClock = mutableClock(now);

        BoundedStreamableServerTransportProvider transport = fixture.create(false, null,
                Duration.ofMinutes(5), 4L, SHARED_SECRET, mutableClock);

        String rawInternalId = "secret-session-token-1234567890abcdef";
        AtomicReference<@Nullable McpStreamableServerTransport> capturedSseTransport = new AtomicReference<>();
        McpStreamableServerSession session = mockSession(rawInternalId);
        when(session.listeningStream(any())).thenAnswer(inv -> {
            capturedSseTransport.set(inv.getArgument(0));
            return mock(McpStreamableServerSession.McpStreamableServerSessionStream.class);
        });
        McpStreamableServerSession.Factory factory = mock(McpStreamableServerSession.Factory.class);
        when(factory.startSession(any())).thenReturn(
                new McpStreamableServerSession.McpStreamableServerSessionInit(session, Mono.just(initResult())));
        transport.setSessionFactory(factory);
        fixture.liveFamilies(transport, "fam-live"::equals);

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
                    () -> List.of(new StringHttpMessageConverter()));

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6713")
    @Test
    @DisplayName("Concurrent OAuth initializations, non-monotonic oldest session eviction, and recovery races with completion or shutdown stay consistent")
    void concurrentOAuthInitNonMonotonicEvictionAndPostLiveCheckRaces() throws Exception {
        OAuthCallerAuthentication callerA = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-a");
        OAuthCallerAuthentication callerB = oauthAuth("oauth:bbbb2222cccc", "client-b", "fam-b");

        // 1. Two concurrent OAuth initialize calls for the same principal increment pendingByPrincipal to 2 and decrement cleanly
        BoundedStreamableServerTransportProvider concurrentInit = newTransport(6L, SHARED_SECRET);
        CountDownLatch bothEntered = new CountDownLatch(2);
        CountDownLatch releaseInits = new CountDownLatch(1);
        AtomicInteger initSeq = new AtomicInteger();
        McpStreamableServerSession.Factory barrierFactory = mock(McpStreamableServerSession.Factory.class);
        when(barrierFactory.startSession(any())).thenAnswer(_ -> {
            int n = initSeq.incrementAndGet();
            bothEntered.countDown();
            assertThat(releaseInits.await(5, TimeUnit.SECONDS)).isTrue();
            return new McpStreamableServerSession.McpStreamableServerSessionInit(
                    mockSession("init-" + n), Mono.just(initResult()));
        });
        concurrentInit.setSessionFactory(barrierFactory);
        fixture.liveFamilies(concurrentInit, ignored -> true);

        String issuedA1;
        String issuedA2;
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            try {
                Future<String> f1 = pool.submit(() -> initializeSession(concurrentInit, callerA));
                Future<String> f2 = pool.submit(() -> initializeSession(concurrentInit, callerA));
                assertThat(bothEntered.await(5, TimeUnit.SECONDS)).isTrue();
                releaseInits.countDown();
                issuedA1 = f1.get(5, TimeUnit.SECONDS);
                issuedA2 = f2.get(5, TimeUnit.SECONDS);
            } finally {
                releaseInits.countDown();
                pool.shutdownNow();
            }
        }
        assertThat(issuedA1).isNotEqualTo(issuedA2);
        assertThat(concurrentInit.activeSessionCount()).isEqualTo(2);
        // 6 sessions allow 3 per principal, and both initializations have given their places back
        initializeSession(concurrentInit, callerA);
        assertThat(concurrentInit.activeSessionCount()).as("a third session evicts none").isEqualTo(3);

        // 2. Non-monotonic lastActivity eviction alongside another principal's session:
        //    Touch issuedA1 later than issuedA2 while callerB also holds a session -> 3rd session for callerA evicts issuedA2
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-09T10:00:00Z"));
        BoundedStreamableServerTransportProvider orderTarget = fixture.create(false, null,
                Duration.ofMinutes(5), 4L, SHARED_SECRET, mutableClock(now));
        orderTarget.setSessionFactory(mockFactory());
        fixture.liveFamilies(orderTarget, ignored -> true);

        initializeSession(orderTarget, callerB);
        now.set(now.get().plusSeconds(5));
        assertThat(sendPost(orderTarget, issuedA1, NOTIFICATION, callerA).statusCode().value()).isEqualTo(202);
        now.set(now.get().plusSeconds(5));
        assertThat(sendPost(orderTarget, issuedA2, NOTIFICATION, callerA).statusCode().value()).isEqualTo(202);
        // Touch issuedA1 again so issuedA1 is newer than issuedA2
        now.set(now.get().plusSeconds(5));
        assertThat(sendPost(orderTarget, issuedA1, NOTIFICATION, callerA).statusCode().value()).isEqualTo(202);
        now.set(now.get().plusSeconds(5));
        String issuedA3 = initializeSession(orderTarget, callerA);
        assertThat(issuedA3).isNotBlank();
        assertThat(orderTarget.activeSessionCount()).isEqualTo(3);
        fixture.liveFamilies(orderTarget, _ -> false);
        assertThat(sendPost(orderTarget, issuedA1, NOTIFICATION, callerA).statusCode().value()).isEqualTo(202);
        assertThat(sendPost(orderTarget, issuedA2, NOTIFICATION, callerA).statusCode().value()).isEqualTo(404);

        // A server that has no session factory yet recovers nothing
        BoundedStreamableServerTransportProvider withoutFactory = newTransport(2L, SHARED_SECRET);
        fixture.liveFamilies(withoutFactory, _ -> true);
        assertThat(sendPost(withoutFactory, issuedA1, NOTIFICATION, callerA).statusCode().value()).isEqualTo(404);

        // 3. Shutdown occurring inside liveFamilies check before recovery acquires admissionLock returns 404
        BoundedStreamableServerTransportProvider closeBeforeLock = newTransport(2L, SHARED_SECRET);
        closeBeforeLock.setSessionFactory(mockFactory());
        fixture.liveFamilies(closeBeforeLock, _ -> {
            closeBeforeLock.closeGracefully().block();
            return true;
        });
        assertThat(sendPost(closeBeforeLock, issuedA1, NOTIFICATION, callerA).statusCode().value()).isEqualTo(404);

        // 4. Second request paused inside liveFamilies while first request finishes recovery reuses existing session
        BoundedStreamableServerTransportProvider existingAfterLiveCheck = newTransport(2L, SHARED_SECRET);
        McpStreamableServerSession.Factory singleFactory = mockFactory();
        existingAfterLiveCheck.setSessionFactory(singleFactory);
        CountDownLatch secondInLiveCheck = new CountDownLatch(1);
        CompletableFuture<@Nullable Void> allowSecondToLock = new CompletableFuture<>();
        AtomicInteger liveChecks = new AtomicInteger();
        fixture.liveFamilies(existingAfterLiveCheck, _ -> {
            if (liveChecks.incrementAndGet() == 1) {
                secondInLiveCheck.countDown();
                allowSecondToLock.join();
            }
            return true;
        });
        try (ExecutorService racePool = Executors.newSingleThreadExecutor()) {
            try {
                Future<Integer> delayed = racePool.submit(
                        () -> sendPost(existingAfterLiveCheck, issuedA1, NOTIFICATION, callerA).statusCode().value());
                assertThat(secondInLiveCheck.await(5, TimeUnit.SECONDS)).isTrue();
                // First recovery completes while delayed thread is paused right after liveFamilies started
                assertThat(sendPost(existingAfterLiveCheck, issuedA1, NOTIFICATION, callerA).statusCode().value())
                        .isEqualTo(202);
                allowSecondToLock.complete(null);
                assertThat(delayed.get(5, TimeUnit.SECONDS)).isEqualTo(202);
                verify(singleFactory, times(1)).startSession(any());
            } finally {
                allowSecondToLock.complete(null);
                racePool.shutdownNow();
            }
        }
    }

    private static void awaitThreadsParked(List<Thread> threads) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            boolean allParked = !threads.isEmpty() && threads.stream().allMatch(t -> {
                Thread.State state = t.getState();
                return state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING;
            });
            if (allParked) {
                return;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("Follower threads did not park on inFlightRecoveries within 5 seconds");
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

    /** A provider without a bean: the endpoint of the server stays at its default. */
    private static ObjectProvider<McpServerStreamableHttpProperties> noStreamableSettings() {
        return new StaticListableBeanFactory().getBeanProvider(McpServerStreamableHttpProperties.class);
    }

    /** Creates a transport for {@code maxSessions} sessions, half of them (at most 16) per principal. */
    private BoundedStreamableServerTransportProvider newTransport(long maxSessions, @Nullable String secret) {
        return fixture.create(false, null, Duration.ofMinutes(5), maxSessions, secret, clock);
    }

    private String initializeSession(BoundedStreamableServerTransportProvider target, OAuthCallerAuthentication auth)
            throws Exception {
        ServerResponse response = sendPost(target, null, INITIALIZE, auth);
        assertThat(response.statusCode()).isEqualTo(HttpStatus.OK);
        String sessionId = response.headers().getFirst(HttpHeaders.MCP_SESSION_ID);
        assertThat(sessionId).isNotBlank();
        return sessionId;
    }

    private ServerResponse sendPost(BoundedStreamableServerTransportProvider target, @Nullable String sessionId, String body,
            OAuthCallerAuthentication auth) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(auth);
        try {
            ServerRequest serverRequest = ServerRequest.create(postRequest(sessionId, body, auth),
                    List.of(new StringHttpMessageConverter()));
            HandlerFunction<ServerResponse> handler = target.getRouterFunction().route(serverRequest).orElseThrow();
            return handler.handle(serverRequest);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static MockHttpServletRequest postRequest(@Nullable String sessionId, String body,
            OAuthCallerAuthentication auth) {
        MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        request.setUserPrincipal(auth);
        request.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
        if (sessionId != null) {
            request.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
        }
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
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
        when(factory.startSession(any())).thenAnswer(_ -> {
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
