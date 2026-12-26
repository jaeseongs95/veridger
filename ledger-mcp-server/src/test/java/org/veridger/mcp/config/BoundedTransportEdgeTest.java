// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import io.modelcontextprotocol.spec.McpStreamableServerTransport;
import io.modelcontextprotocol.spec.ProtocolVersions;
import jakarta.servlet.AsyncEvent;
import jakarta.servlet.AsyncListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import java.io.IOException;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentMatchers;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
import org.veridger.mcp.support.TestMcpProperties;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests covering boundary, error, SSE stream, keep-alive, eviction, capacity reclamation, and shutdown race
 * branches of {@link BoundedStreamableServerTransportProvider} and {@link McpTransportConfiguration}.
 */
@VeridgerKind("UNIT")
class BoundedTransportEdgeTest {

    private static final String REFUSED_WRITE = "simulated refused write";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    @RegisterExtension
    private final TransportFixture fixture = new TransportFixture(rawMapper);
    private final ServerResponse.Context sseContext = () -> List.of(new JacksonJsonHttpMessageConverter(rawMapper));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6664")
    @Test
    @DisplayName("the constructor wires the settings and the router function, and refuses unusable session settings")
    void constructorValidationAndSpringWiring() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        McpServerStreamableHttpProperties streamable = TransportFixture.streamable(true, null);
        LedgerMcpProperties mcpProps = TestMcpProperties.of("test-token-0123456789", List.of("127.0.0.1"),
                List.of(), DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofMinutes(10), 25L,
                Duration.ZERO);
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        OAuthEndpointPolicy policy = TransportFixture.oauthOn();

        BoundedStreamableServerTransportProvider transport = fixture.closedAfterTest(
                new BoundedStreamableServerTransportProvider(rawMapper, streamable, mcpProps, clock, tokens, policy, new SecureRandom()));
        McpTransportConfiguration config = new McpTransportConfiguration();
        assertThat(config.webMvcStreamableServerRouterFunction(transport)).isSameAs(transport.getRouterFunction());
        assertThat(transport.activeSessionCount()).isZero();

        assertThatThrownBy(() -> fixture.create(false, null, Duration.ofSeconds(30), -1L, clock))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("positive");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7897")
    @Test
    @DisplayName("PERF-MCP-04: the keep-alive interval is the one of the settings unless Spring AI's own is set; 0s turns it off, and an interval that is not positive or not shorter than the idle timeout is refused")
    void theKeepAliveIntervalIsResolved() {
        LedgerMcpProperties defaults = TestMcpProperties.bound(Map.of());
        LedgerMcpProperties off = TestMcpProperties.bound(Map.of("keep-alive-interval", "0s"));

        assertThat(McpTransportConfiguration.resolveKeepAlive(null, defaults)).isEqualTo(Duration.ofSeconds(30));
        assertThat(McpTransportConfiguration.resolveKeepAlive(Duration.ofSeconds(15), defaults))
                .isEqualTo(Duration.ofSeconds(15));
        assertThat(McpTransportConfiguration.resolveKeepAlive(null, off)).isNull();
        for (Duration refused : List.of(Duration.ZERO, Duration.ofSeconds(-5))) {
            assertThatThrownBy(() -> McpTransportConfiguration.resolveKeepAlive(refused, defaults))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("keep-alive-interval");
        }
        for (Duration refused : List.of(TestMcpProperties.SESSION_IDLE_TIMEOUT, Duration.ofMinutes(45))) {
            assertThatThrownBy(() -> McpTransportConfiguration.resolveKeepAlive(refused, defaults))
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("session-idle-timeout");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6665")
    @Test
    @DisplayName("GET, POST, and DELETE reject blank session IDs")
    void rejectsBlankSessionIds() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 2L, clock);

        MockHttpServletRequest getBlankSession = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        getBlankSession.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        getBlankSession.addHeader(HttpHeaders.MCP_SESSION_ID, "   ");
        assertThat(dispatch(transport, getBlankSession).statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        MockHttpServletRequest postBlankSession = postRequest(
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}", "   ");
        assertThat(dispatch(transport, postBlankSession).statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        MockHttpServletRequest deleteBlankSession = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        deleteBlankSession.addHeader(HttpHeaders.MCP_SESSION_ID, "   ");
        assertThat(dispatch(transport, deleteBlankSession).statusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6666")
    @Test
    @DisplayName("notifyClients delivers to listening sessions and isolates IllegalStateException and McpError failures")
    void notifyClientsDeliversAndIsolatesFailures() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 4L, clock);

        McpStreamableServerSession postOnly = stubMockSession("s-post-only");
        when(postOnly.hasListeningStream()).thenReturn(false);

        McpStreamableServerSession failingIllegalState = stubMockSession("s-fail-ise");
        when(failingIllegalState.hasListeningStream()).thenReturn(true);
        when(failingIllegalState.sendNotification(eq("notifications/tools/list_changed"), any()))
                .thenReturn(Mono.error(new IllegalStateException("stream closed")));

        McpStreamableServerSession failingMcpError = stubMockSession("s-fail-mcp");
        when(failingMcpError.hasListeningStream()).thenReturn(true);
        when(failingMcpError.sendNotification(eq("notifications/tools/list_changed"), any()))
                .thenReturn(Mono.error(McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR).message("broken").build()));

        McpStreamableServerSession healthy = stubMockSession("s-healthy");
        when(healthy.hasListeningStream()).thenReturn(true);
        when(healthy.sendNotification(eq("notifications/tools/list_changed"), any())).thenReturn(Mono.empty());

        installSequenceFactory(transport, postOnly, failingIllegalState, failingMcpError, healthy);
        for (int i = 1; i <= 4; i++) {
            assertThat(dispatch(transport, initRequest(i)).statusCode()).isEqualTo(HttpStatus.OK);
        }

        transport.notifyClients("notifications/tools/list_changed", Map.of("revision", 7)).block();

        verify(postOnly, never()).sendNotification(anyString(), any());
        verify(failingIllegalState).sendNotification("notifications/tools/list_changed", Map.of("revision", 7));
        verify(failingMcpError).sendNotification("notifications/tools/list_changed", Map.of("revision", 7));
        verify(healthy).sendNotification("notifications/tools/list_changed", Map.of("revision", 7));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6667")
    @Test
    @DisplayName("closeGracefully isolates session close failures and closes remaining active sessions")
    void closeGracefullyIsolatesSessionCloseFailures() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 3L, clock);

        McpStreamableServerSession failIse = stubMockSession("c-ise");
        when(failIse.closeGracefully()).thenReturn(Mono.error(new IllegalStateException("already closed")));

        McpStreamableServerSession failMcp = stubMockSession("c-mcp");
        when(failMcp.closeGracefully())
                .thenReturn(Mono.error(McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR).message("close err").build()));

        McpStreamableServerSession ok = stubMockSession("c-ok");
        when(ok.closeGracefully()).thenReturn(Mono.empty());

        installSequenceFactory(transport, failIse, failMcp, ok);
        for (int i = 1; i <= 3; i++) {
            assertThat(dispatch(transport, initRequest(i)).statusCode()).isEqualTo(HttpStatus.OK);
        }
        assertThat(transport.activeSessionCount()).isEqualTo(3);

        transport.closeGracefully().block();

        assertThat(transport.activeSessionCount()).isZero();
        verify(failIse).closeGracefully();
        verify(failMcp).closeGracefully();
        verify(ok).closeGracefully();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6668")
    @Test
    @DisplayName("evictIdleSessions keeps fresh and in-flight sessions and handles close errors on evicted sessions")
    void evictIdleSessionsPreservesInFlightAndHandlesCloseErrors() throws Exception {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T00:00:00Z"));
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 3L,
                mutableClock(now));

        McpStreamableServerSession expiredFailingClose = stubMockSession("s-expired");
        when(expiredFailingClose.closeGracefully()).thenReturn(Mono.error(new IllegalStateException("evict close error")));

        McpStreamableServerSession inFlightSession = stubMockSession("s-inflight");
        when(inFlightSession.closeGracefully()).thenReturn(Mono.empty());
        CountDownLatch inFlightStarted = new CountDownLatch(1);
        Sinks.Empty<Void> releaseInFlight = Sinks.empty();
        McpStreamableServerSession.McpStreamableServerSessionStream responseStream = mock(
                McpStreamableServerSession.McpStreamableServerSessionStream.class);
        when(inFlightSession.responseStream(any())).thenReturn(responseStream);
        when(responseStream.handle(any(McpSchema.JSONRPCRequest.class))).thenAnswer(
                _ -> Mono.fromRunnable(inFlightStarted::countDown).then(releaseInFlight.asMono()));

        McpStreamableServerSession freshSession = stubMockSession("s-fresh");
        when(freshSession.closeGracefully()).thenReturn(Mono.empty());

        installSequenceFactory(transport, expiredFailingClose, inFlightSession, freshSession);
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dispatch(transport, initRequest(2)).statusCode()).isEqualTo(HttpStatus.OK);

        // Execute the SSE callback on a background thread blocked in handle() so inFlight is genuinely 1.
        MockHttpServletRequest pendingPing = postRequest("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"ping\"}", "s-inflight");
        pendingPing.setAsyncSupported(true);
        ServerResponse pendingResponse = dispatch(transport, pendingPing);
        assertThat(pendingResponse.statusCode()).isEqualTo(HttpStatus.OK);
        MockHttpServletResponse sseOut = new MockHttpServletResponse();
        AtomicReference<@Nullable Throwable> sseFailure = new AtomicReference<>();
        Thread sseWorker = new Thread(() -> {
            try {
                pendingResponse.writeTo(pendingPing, sseOut, sseContext);
            } catch (ServletException | IOException failure) {
                sseFailure.set(failure);
            }
        });
        sseWorker.start();
        try {
            assertThat(inFlightStarted.await(5, TimeUnit.SECONDS)).isTrue();

            // Advance 25s and initialize s-fresh so it stays within the 30s timeout when we advance another 10s.
            now.set(now.get().plusSeconds(25));
            assertThat(dispatch(transport, initRequest(3)).statusCode()).isEqualTo(HttpStatus.OK);

            // Advance +10s (total 35s since s-expired and s-inflight, 10s since s-fresh).
            now.set(now.get().plusSeconds(10));
            transport.evictIdleSessions();

            // Only s-expired should have been evicted; s-inflight (inFlight=1) and s-fresh (10s old) remain.
            assertThat(transport.activeSessionCount()).isEqualTo(2);
            verify(expiredFailingClose).closeGracefully();
            verify(inFlightSession, never()).closeGracefully();
            verify(freshSession, never()).closeGracefully();
        } finally {
            releaseInFlight.emitEmpty(Sinks.EmitFailureHandler.FAIL_FAST);
            sseWorker.join(5000);
        }
        assertThat(sseFailure.get()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6669")
    @Test
    @DisplayName("reclaimCapacity evicts oldest disconnected candidate and also reclaims idle-expired open streams")
    void reclaimCapacitySelectsOldestAndReclaimsIdleExpiredOpenStreams() throws Exception {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T00:00:00Z"));
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofMinutes(5), 2L,
                mutableClock(now));

        McpStreamableServerSession newerDisconnected = stubMockSession("s-newer");
        when(newerDisconnected.hasOpenStream()).thenReturn(false);

        McpStreamableServerSession olderDisconnected = stubMockSession("s-older");
        when(olderDisconnected.hasOpenStream()).thenReturn(false);

        McpStreamableServerSession openStreamSession = stubMockSession("s-open");
        when(openStreamSession.hasOpenStream()).thenReturn(true);

        McpStreamableServerSession replacement1 = stubMockSession("s-rep-1");
        McpStreamableServerSession replacement2 = stubMockSession("s-rep-2");

        installSequenceFactory(transport, olderDisconnected, newerDisconnected, replacement1, openStreamSession, replacement2);

        // Initialize s-older at t=0s and s-newer at t=10s.
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);
        now.set(now.get().plusSeconds(10));
        assertThat(dispatch(transport, initRequest(2)).statusCode()).isEqualTo(HttpStatus.OK);

        // Advance past 1-minute pressure grace (t=90s): both are past pressureCutoff, s-older must be reclaimed first.
        now.set(now.get().plusSeconds(80));
        assertThat(dispatch(transport, initRequest(3)).statusCode()).isEqualTo(HttpStatus.OK);
        verify(olderDisconnected).closeGracefully();
        verify(newerDisconnected, never()).closeGracefully();

        // Delete s-rep-1 and admit s-open (with open stream) at t=90s, while s-newer is touched so it stays active.
        MockHttpServletRequest delRep1 = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        delRep1.addHeader(HttpHeaders.MCP_SESSION_ID, "s-rep-1");
        assertThat(dispatch(transport, delRep1).statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dispatch(transport, initRequest(4)).statusCode()).isEqualTo(HttpStatus.OK);

        // Advance 4 minutes and refresh s-newer so only s-open exceeds the 5-minute sessionIdleTimeout at t=90s+6m.
        now.set(now.get().plus(Duration.ofMinutes(4)));
        MockHttpServletRequest touchNewer = postRequest(
                "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", "s-newer");
        assertThat(dispatch(transport, touchNewer).statusCode()).isEqualTo(HttpStatus.ACCEPTED);

        now.set(now.get().plus(Duration.ofMinutes(2)));
        // Now s-open is 6m idle (> 5m timeout) even though hasOpenStream() is true; s-newer is only 2m idle.
        // Reclaim must evict s-open because lastActivity.isBefore(cutoff) overrides hasOpenStream().
        assertThat(dispatch(transport, initRequest(5)).statusCode()).isEqualTo(HttpStatus.OK);
        verify(openStreamSession).closeGracefully();
        assertThat(transport.activeSessionCount()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6670")
    @Test
    @DisplayName("initialize racing with closeGracefully closes newly created session and returns 503")
    void initializeRacingWithShutdownClosesSessionAndReturns503() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 2L, clock);

        McpStreamableServerSession racingSession = stubMockSession("s-racing");
        transport.setSessionFactory(_ -> {
            transport.closeGracefully().block();
            return new McpStreamableServerSession.McpStreamableServerSessionInit(
                    racingSession, Mono.just(initializeResult()));
        });

        ServerResponse response = dispatch(transport, initRequest(1));
        assertThat(response.statusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(transport.activeSessionCount()).isZero();
        verify(racingSession).closeGracefully();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6671")
    @Test
    @DisplayName("GET SSE replays events for Last-Event-ID, skips blank Last-Event-ID, and closes stream on complete, timeout, and error")
    void getSseReplayAndAsyncLifecycleCallbacks() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 2L, clock);

        AtomicInteger replayCalls = new AtomicInteger();
        AtomicReference<@Nullable McpStreamableServerTransport> capturedTransport = new AtomicReference<>();
        McpSchema.JSONRPCNotification replayedMessage = new McpSchema.JSONRPCNotification(
                McpSchema.JSONRPC_VERSION, "notifications/replayed", Map.of("seq", 1));

        McpStreamableServerSession session = new McpStreamableServerSession(
                "s-sse", null, null, Duration.ofSeconds(5), Map.of(), Map.of()) {
            @Override
            public McpStreamableServerSessionStream listeningStream(McpStreamableServerTransport sseTransport) {
                capturedTransport.set(sseTransport);
                return super.listeningStream(sseTransport);
            }

            @Override
            public Flux<McpSchema.JSONRPCMessage> replay(Object lastEventId) {
                replayCalls.incrementAndGet();
                return Flux.just(replayedMessage);
            }
        };
        installSequenceFactory(transport, session);
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);

        // Blank Last-Event-ID should NOT invoke replay.
        MockHttpServletRequest blankLastEvent = getSseRequest("s-sse", "   ");
        MockHttpServletResponse blankResp = new MockHttpServletResponse();
        dispatch(transport, blankLastEvent).writeTo(blankLastEvent, blankResp, sseContext);
        assertThat(replayCalls.get()).isZero();
        assertThat(session.hasListeningStream()).isTrue();
        invokeAsyncComplete(blankLastEvent);
        assertThat(session.hasListeningStream()).isFalse();

        // Non-blank Last-Event-ID replays message onto SSE output stream.
        MockHttpServletRequest replayReq = getSseRequest("s-sse", "evt-41");
        MockHttpServletResponse replayResp = new MockHttpServletResponse();
        dispatch(transport, replayReq).writeTo(replayReq, replayResp, sseContext);
        assertThat(replayCalls.get()).isEqualTo(1);
        assertThat(replayResp.getContentAsString()).contains("event:message", "notifications/replayed");
        invokeAsyncTimeout(replayReq);
        assertThat(session.hasListeningStream()).isFalse();

        // Async error callback marks transport closed and closes stream.
        MockHttpServletRequest errorReq = getSseRequest("s-sse", null);
        dispatch(transport, errorReq).writeTo(errorReq, new MockHttpServletResponse(), sseContext);
        assertThat(session.hasListeningStream()).isTrue();
        McpStreamableServerTransport closedTransport = Objects.requireNonNull(capturedTransport.get());
        invokeAsyncError(errorReq, new IOException("peer reset"));
        assertThat(session.hasListeningStream()).isFalse();
        assertThatThrownBy(() -> closedTransport.sendMessage(replayedMessage).block())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already closed");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6672")
    @Test
    @DisplayName("POST handles JSONRPCResponse 202, SSE error frames with and without jsonRpcError, message IDs, unmarshalFrom, closeGracefully, a write that the container refuses, and async error")
    void postResponseAndSseTransportErrorAndHelperPaths() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 2L, clock);

        McpStreamableServerSession session = stubMockSession("s-post");
        installSequenceFactory(transport, session);
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);

        // 1. JSONRPCResponse accepted -> 202 Accepted.
        MockHttpServletRequest rpcResp = postRequest("{\"jsonrpc\":\"2.0\",\"id\":10,\"result\":{\"ok\":true}}", "s-post");
        assertThat(dispatch(transport, rpcResp).statusCode()).isEqualTo(HttpStatus.ACCEPTED);
        verify(session).accept(any(McpSchema.JSONRPCResponse.class));

        // 2. JSONRPCRequest throwing McpError with structured JSONRPCError -> writes SSE error frame.
        doAnswer(_ -> {
            throw McpError.builder(McpSchema.ErrorCodes.INVALID_PARAMS).message("bad param value").build();
        }).when(session).responseStream(any());
        MockHttpServletRequest errReq1 = postRequest("{\"jsonrpc\":\"2.0\",\"id\":21,\"method\":\"tools/call\"}", "s-post");
        errReq1.setAsyncSupported(true);
        MockHttpServletResponse errResp1 = new MockHttpServletResponse();
        dispatch(transport, errReq1).writeTo(errReq1, errResp1, sseContext);
        assertThat(errResp1.getContentAsString()).contains("event:message", "\"id\":21", "bad param value");

        // 3. JSONRPCRequest throwing McpError with null jsonRpcError -> writes fallback INTERNAL_ERROR frame.
        doAnswer(_ -> {
            throw new NullJsonRpcMcpError();
        }).when(session).responseStream(any());
        MockHttpServletRequest errReq2 = postRequest("{\"jsonrpc\":\"2.0\",\"id\":22,\"method\":\"tools/call\"}", "s-post");
        errReq2.setAsyncSupported(true);
        MockHttpServletResponse errResp2 = new MockHttpServletResponse();
        dispatch(transport, errReq2).writeTo(errReq2, errResp2, sseContext);
        assertThat(errResp2.getContentAsString()).contains("event:message", "\"id\":22", "Internal error");

        // 4. Exercise messageId, unmarshalFrom, closeGracefully, closed-stream sendError catch, and double close.
        AtomicReference<@Nullable Map<String, String>> unmarshalled = new AtomicReference<>();
        doAnswer(inv -> {
            McpStreamableServerTransport sseTransport = inv.getArgument(0);
            unmarshalled.set(sseTransport.unmarshalFrom(Map.of("key", "val"), new TypeRef<>() {
            }));
            McpSchema.JSONRPCNotification withId = new McpSchema.JSONRPCNotification(
                    McpSchema.JSONRPC_VERSION, "notifications/progress", Map.of("step", 1));
            sseTransport.sendMessage(withId, "evt-99").block();
            sseTransport.closeGracefully().block();
            throw McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR).message("after close").build();
        }).when(session).responseStream(any());
        MockHttpServletRequest helperReq = postRequest("{\"jsonrpc\":\"2.0\",\"id\":23,\"method\":\"tools/call\"}", "s-post");
        helperReq.setAsyncSupported(true);
        MockHttpServletResponse helperResp = new MockHttpServletResponse();
        dispatch(transport, helperReq).writeTo(helperReq, helperResp, sseContext);
        assertThat(unmarshalled.get()).containsEntry("key", "val");
        assertThat(helperResp.getContentAsString()).contains("id:evt-99", "event:message", "notifications/progress");
        assertThat(helperResp.getContentAsString()).doesNotContain("after close");

        // 5. A write that fails (a broken connection, a response that the container has ended) closes the stream.
        AtomicInteger writeFailuresChecked = new AtomicInteger();
        doAnswer(inv -> {
            McpStreamableServerTransport sseTransport = inv.getArgument(0);
            McpSchema.JSONRPCNotification msg = new McpSchema.JSONRPCNotification(
                    McpSchema.JSONRPC_VERSION, "notifications/fail", Map.of());
            assertThatThrownBy(() -> sseTransport.sendMessage(msg).block())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Failed to write SSE event")
                    .hasRootCauseMessage(REFUSED_WRITE);
            // Subsequent sendMessage hits the fast closed check before locking.
            assertThatThrownBy(() -> sseTransport.sendMessage(msg).block())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("already closed");
            writeFailuresChecked.incrementAndGet();
            throw McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR).message("write failed").build();
        }).when(session).responseStream(any());
        for (boolean endedByTheContainer : List.of(false, true)) {
            MockHttpServletRequest writeReq = postRequest("{\"jsonrpc\":\"2.0\",\"id\":24,\"method\":\"tools/call\"}", "s-post");
            writeReq.setAsyncSupported(true);
            dispatch(transport, writeReq).writeTo(writeReq, new FailingOutputStreamResponse(endedByTheContainer), sseContext);
        }
        assertThat(writeFailuresChecked.get()).isEqualTo(2);

        // 6. POST SSE async onError callback marks transport closed before completion.
        MockHttpServletRequest asyncErrReq = postRequest("{\"jsonrpc\":\"2.0\",\"id\":25,\"method\":\"tools/call\"}", "s-post");
        asyncErrReq.setAsyncSupported(true);
        doAnswer(_ -> {
            invokeAsyncError(asyncErrReq, new IOException("socket closed"));
            throw McpError.builder(McpSchema.ErrorCodes.INVALID_REQUEST).message("suppressed after error").build();
        }).when(session).responseStream(any());
        MockHttpServletResponse asyncErrResp = new MockHttpServletResponse();
        dispatch(transport, asyncErrReq).writeTo(asyncErrReq, asyncErrResp, sseContext);
        assertThat(asyncErrResp.getContentAsString()).doesNotContain("suppressed after error");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6673")
    @Test
    @DisplayName("keepAlive scheduler pings only listening SSE sessions and releases the stream when ping fails")
    void keepAliveSchedulerPingsListeningSessionAndReleasesOnFailure() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, Duration.ofMillis(25),
                Duration.ofSeconds(30), 2L, clock);

        CountDownLatch released = new CountDownLatch(1);
        McpStreamableServerSession listening = stubMockSession("s-listening");
        when(listening.hasListeningStream()).thenReturn(true);
        when(listening.sendRequest(eq("ping"), isNull(), ArgumentMatchers.any()))
                .thenReturn(Mono.error(new IllegalStateException("dead SSE pipe")));
        doAnswer(_ -> {
            released.countDown();
            return null;
        }).when(listening).releaseListeningStream();

        McpStreamableServerSession postOnly = stubMockSession("s-post-only");
        when(postOnly.hasListeningStream()).thenReturn(false);

        installSequenceFactory(transport, listening, postOnly);
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dispatch(transport, initRequest(2)).statusCode()).isEqualTo(HttpStatus.OK);

        assertThat(released.await(3, TimeUnit.SECONDS))
                .as("keep-alive scheduler must invoke releaseListeningStream on failed ping")
                .isTrue();
        verify(postOnly, never()).sendRequest(anyString(), any(), ArgumentMatchers.any());
    }

    private static ServerResponse dispatch(BoundedStreamableServerTransportProvider provider,
            MockHttpServletRequest servletRequest) throws Exception {
        ServerRequest request = ServerRequest.create(servletRequest, List.of(new StringHttpMessageConverter()));
        HandlerFunction<ServerResponse> handler = provider.getRouterFunction().route(request).orElseThrow();
        return handler.handle(request);
    }

    private static McpStreamableServerSession stubMockSession(String id) {
        McpStreamableServerSession session = mock(McpStreamableServerSession.class);
        when(session.getId()).thenReturn(id);
        when(session.closeGracefully()).thenReturn(Mono.empty());
        when(session.delete()).thenReturn(Mono.empty());
        when(session.accept(any(McpSchema.JSONRPCNotification.class))).thenReturn(Mono.empty());
        when(session.accept(any(McpSchema.JSONRPCResponse.class))).thenReturn(Mono.empty());
        return session;
    }

    private static void installSequenceFactory(BoundedStreamableServerTransportProvider provider,
            McpStreamableServerSession... sessions) {
        Queue<McpStreamableServerSession> queue = new ArrayDeque<>(List.of(sessions));
        provider.setSessionFactory(_ -> {
            McpStreamableServerSession next = queue.remove();
            return new McpStreamableServerSession.McpStreamableServerSessionInit(
                    next, Mono.just(initializeResult()));
        });
    }

    private static McpSchema.InitializeResult initializeResult() {
        return McpSchema.InitializeResult.builder(ProtocolVersions.MCP_2025_03_26,
                McpSchema.ServerCapabilities.builder().tools(true).build(),
                McpSchema.Implementation.builder("veridger-test", "1.0.0").build()).build();
    }

    private static MockHttpServletRequest initRequest(int id) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + McpSchema.METHOD_INITIALIZE
                + "\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"edge-client\",\"version\":\"1.0\"}}}";
        return postRequest(body, null);
    }

    private static MockHttpServletRequest postRequest(String body, @Nullable String sessionId) {
        MockHttpServletRequest req = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        req.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
        req.setContentType(MediaType.APPLICATION_JSON_VALUE);
        if (sessionId != null) {
            req.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
        }
        req.setContent(body.getBytes(StandardCharsets.UTF_8));
        return req;
    }

    private static MockHttpServletRequest getSseRequest(String sessionId, @Nullable String lastEventId) {
        MockHttpServletRequest req = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        req.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        req.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
        if (lastEventId != null) {
            req.addHeader(HttpHeaders.LAST_EVENT_ID, lastEventId);
        }
        req.setAsyncSupported(true);
        return req;
    }

    private static void invokeAsyncComplete(MockHttpServletRequest request) throws IOException {
        MockAsyncContext async = (MockAsyncContext) request.getAsyncContext();
        assertThat(async).isNotNull();
        for (AsyncListener listener : List.copyOf(async.getListeners())) {
            listener.onComplete(new AsyncEvent(async));
        }
    }

    private static void invokeAsyncTimeout(MockHttpServletRequest request) throws IOException {
        MockAsyncContext async = (MockAsyncContext) request.getAsyncContext();
        assertThat(async).isNotNull();
        for (AsyncListener listener : List.copyOf(async.getListeners())) {
            listener.onTimeout(new AsyncEvent(async));
        }
    }

    private static void invokeAsyncError(MockHttpServletRequest request, Throwable error) throws IOException {
        MockAsyncContext async = (MockAsyncContext) request.getAsyncContext();
        assertThat(async).isNotNull();
        for (AsyncListener listener : List.copyOf(async.getListeners())) {
            listener.onError(new AsyncEvent(async, error));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6674")
    @Test
    @DisplayName("idle sweep continues after a transient exception and an unstarted SSE POST does not leak inFlight")
    void idleSweepSurvivesExceptionAndUnstartedSseDoesNotLeakInFlight() throws Exception {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T00:00:00Z"));
        // The first reading of the clock by the idle sweep (a thread of the transport, never the thread of this test) fails once.
        Thread testThread = Thread.currentThread();
        AtomicBoolean sweepFaulted = new AtomicBoolean();
        Clock flakyClock = new Clock() {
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
                if (Thread.currentThread() != testThread && sweepFaulted.compareAndSet(false, true)) {
                    throw new IllegalStateException("transient clock fault");
                }
                return now.get();
            }
        };
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofMillis(200), 2L,
                flakyClock);
        McpStreamableServerSession session = mock(McpStreamableServerSession.class);
        when(session.getId()).thenReturn("s-unstarted-sse");
        CountDownLatch evicted = new CountDownLatch(1);
        when(session.closeGracefully()).thenAnswer(_ -> {
            evicted.countDown();
            return Mono.empty();
        });
        transport.setSessionFactory(_ -> new McpStreamableServerSession.McpStreamableServerSessionInit(
                session, Mono.just(initializeResult())));

        ServerResponse initResp = dispatch(transport, initRequest(1));
        assertThat(initResp.statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(transport.activeSessionCount()).isEqualTo(1);

        // JSON-RPC request POST returns ServerResponse.sse(...) whose callback never starts
        ServerResponse sseResp = dispatch(transport,
                postRequest("{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\",\"params\":{}}",
                        "s-unstarted-sse"));
        assertThat(sseResp.statusCode()).isEqualTo(HttpStatus.OK);

        now.set(now.get().plusSeconds(10));
        assertThat(evicted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(sweepFaulted).isTrue();
        assertThat(transport.activeSessionCount()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6675")
    @Test
    @DisplayName("evictIdleSessions isolates synchronous closeGracefully RuntimeException and closes remaining expired sessions")
    void evictIdleSessionsIsolatesSynchronousCloseRuntimeException() throws Exception {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T00:00:00Z"));
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 2L,
                mutableClock(now));

        McpStreamableServerSession syncThrow = stubMockSession("s-sync-throw");
        when(syncThrow.closeGracefully()).thenThrow(new IllegalStateException("sync close exploded"));

        McpStreamableServerSession healthy = stubMockSession("s-healthy-evict");
        when(healthy.closeGracefully()).thenReturn(Mono.empty());

        installSequenceFactory(transport, syncThrow, healthy);
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dispatch(transport, initRequest(2)).statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(transport.activeSessionCount()).isEqualTo(2);

        now.set(now.get().plusSeconds(31));
        transport.evictIdleSessions();

        assertThat(transport.activeSessionCount()).isZero();
        verify(syncThrow).closeGracefully();
        verify(healthy).closeGracefully();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6676")
    @Test
    @DisplayName("a request whose session is deleted before its SSE stream starts is answered on that stream with a JSON-RPC error of its id, and the session does not get it")
    void aRequestWhoseSessionGoesBeforeTheStreamIsAnsweredWithAnError() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 2L, clock);

        McpStreamableServerSession session = stubMockSession("s-gone-before-sse");
        installSequenceFactory(transport, session);
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);

        MockHttpServletRequest postReq = postRequest(
                "{\"jsonrpc\":\"2.0\",\"id\":42,\"method\":\"tools/list\"}", "s-gone-before-sse");
        postReq.setAsyncSupported(true);
        ServerResponse sseResponse = dispatch(transport, postReq);
        assertThat(sseResponse.statusCode()).isEqualTo(HttpStatus.OK);

        // Close/delete the session before the SSE callback executes
        MockHttpServletRequest deleteReq = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        deleteReq.addHeader(HttpHeaders.MCP_SESSION_ID, "s-gone-before-sse");
        assertThat(dispatch(transport, deleteReq).statusCode()).isEqualTo(HttpStatus.OK);
        assertThat(transport.activeSessionCount()).isZero();

        MockHttpServletResponse sseOut = new MockHttpServletResponse();
        sseResponse.writeTo(postReq, sseOut, sseContext);
        verify(session, never()).responseStream(any());
        String data = sseOut.getContentAsString().lines().filter(line -> line.startsWith("data:")).findFirst().orElseThrow();
        JsonNode answer = rawMapper.readTree(data.substring("data:".length()));
        assertThat(answer.path("id").asInt()).isEqualTo(42);
        assertThat(answer.path("error").path("code").asInt()).isEqualTo(McpSchema.ErrorCodes.INVALID_REQUEST);
        assertThat(answer.path("error").path("message").asString()).isEqualTo("Session not found");
    }

    /** When the session goes: before its listening stream starts, or while the stream is being attached to it. */
    private enum SessionEnd {
        BEFORE_THE_STREAM,
        WHILE_IT_IS_ATTACHED
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8087")
    @ParameterizedTest
    @EnumSource(SessionEnd.class)
    @DisplayName("a listening stream that opens while its session is deleted is ended and not left open without a session")
    void aListeningStreamOfADeletedSessionIsEnded(SessionEnd moment) throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), 2L, clock);
        MockHttpServletRequest deleteReq = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        deleteReq.addHeader(HttpHeaders.MCP_SESSION_ID, "s-deleted");
        McpStreamableServerSession session = new McpStreamableServerSession(
                "s-deleted", null, null, Duration.ofSeconds(5), Map.of(), Map.of()) {
            @Override
            public McpStreamableServerSessionStream listeningStream(McpStreamableServerTransport sseTransport) {
                if (moment == SessionEnd.WHILE_IT_IS_ATTACHED) {
                    deleteSession(transport, deleteReq);
                }
                return super.listeningStream(sseTransport);
            }
        };
        installSequenceFactory(transport, session);
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);
        MockHttpServletRequest get = getSseRequest("s-deleted", null);
        ServerResponse opened = dispatch(transport, get);
        if (moment == SessionEnd.BEFORE_THE_STREAM) {
            deleteSession(transport, deleteReq);
        }

        opened.writeTo(get, new MockHttpServletResponse(), sseContext);

        assertThat(transport.activeSessionCount()).isZero();
        assertThat(session.hasOpenStream()).isFalse();
    }

    private static void deleteSession(BoundedStreamableServerTransportProvider transport, MockHttpServletRequest request) {
        assertThatCode(() -> assertThat(dispatch(transport, request).statusCode()).isEqualTo(HttpStatus.OK))
                .doesNotThrowAnyException();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6889")
    @Test
    @DisplayName("the keep-alive scheduler pings a listening session at every interval, a disallowed DELETE is 405 and a closed transport refuses every method")
    void keepAliveRepeats() throws Exception {
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        // the scheduler of the SDK gives each ping one interval to be answered, measured on a timer that is armed before the
        // answer is seen: an interval of a few milliseconds lets a pause of the JVM (a collection, a busy machine) between the
        // two count as an unanswered ping and release the stream, so the interval is long enough for no pause to reach it
        BoundedStreamableServerTransportProvider transport = fixture.create(true, Duration.ofMillis(250),
                Duration.ofSeconds(30), 2L, clock);

        assertThat(transport.hasListeningStream(null)).isFalse();
        assertThat(transport.hasListeningStream("unknown")).isFalse();

        // The scheduler keeps ticking: a listening session that answers its pings is pinged again and again
        McpStreamableServerSession listening = stubMockSession("s-pinged");
        when(listening.hasListeningStream()).thenReturn(true);
        when(listening.sendRequest(eq("ping"), isNull(), ArgumentMatchers.any()))
                .thenReturn(Mono.empty());
        installSequenceFactory(transport, listening);
        assertThat(dispatch(transport, initRequest(1)).statusCode()).isEqualTo(HttpStatus.OK);
        verify(listening, timeout(10_000).atLeast(3))
                .sendRequest(eq("ping"), isNull(), ArgumentMatchers.any());
        verify(listening, never()).releaseListeningStream();

        // Disallowed DELETE returns 405 Method Not Allowed
        MockHttpServletRequest delReq = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
        delReq.addHeader(HttpHeaders.MCP_SESSION_ID, "any");
        assertThat(dispatch(transport, delReq).statusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);

        // After closeGracefully, GET/POST/DELETE all return 503 Service Unavailable
        transport.closeGracefully().block();
        assertThat(dispatch(transport, getSseRequest("any", null)).statusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(dispatch(transport, initRequest(99)).statusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(dispatch(transport, delReq).statusCode())
                .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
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

    private static final class NullJsonRpcMcpError extends McpError {

        @Serial
        private static final long serialVersionUID = 1L;

        NullJsonRpcMcpError() {
            super(new McpSchema.JSONRPCResponse.JSONRPCError(McpSchema.ErrorCodes.INTERNAL_ERROR, "placeholder", null));
        }

        @Override
        public McpSchema.JSONRPCResponse.@Nullable JSONRPCError getJsonRpcError() {
            return null;
        }
    }

    /** A response that refuses every write: with an exception of the connection, or as a container refuses one that it has ended. */
    @RequiredArgsConstructor
    private static final class FailingOutputStreamResponse extends MockHttpServletResponse {

        private final boolean endedByTheContainer;

        @Override
        public ServletOutputStream getOutputStream() {
            return new ServletOutputStream() {
                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener writeListener) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void write(int b) throws IOException {
                    refuse();
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    refuse();
                }
            };
        }

        private void refuse() throws IOException {
            if (endedByTheContainer) {
                throw new IllegalStateException(REFUSED_WRITE);
            }
            throw new IOException(REFUSED_WRITE);
        }
    }
}
