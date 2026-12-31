// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpError;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import io.modelcontextprotocol.spec.ProtocolVersions;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.InOrder;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import org.veridger.testing.Waits;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * MSC (unit): a session misses a {@code list_changed} notification when its listening stream is not open yet, was
 * released, or fails while the server writes to it. The notification is kept for the session, once per method with its
 * latest params, and goes out when the session opens its next listening stream. No other notification is kept, and none
 * goes out twice. The session orders the opening of a stream and a notification, so the notification reaches the old
 * stream or the new one and is never lost in between.
 */
@VeridgerKind("UNIT")
class BoundedTransportMissedChangeTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    private static final String TOOLS_CHANGED = McpSchema.METHOD_NOTIFICATION_TOOLS_LIST_CHANGED;
    private static final String PROMPTS_CHANGED = McpSchema.METHOD_NOTIFICATION_PROMPTS_LIST_CHANGED;
    private static final String RESOURCES_CHANGED = McpSchema.METHOD_NOTIFICATION_RESOURCES_LIST_CHANGED;
    private static final Duration DEADLINE = Waits.STUCK;

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    @RegisterExtension
    private final TransportFixture fixture = new TransportFixture(rawMapper);
    private final ServerResponse.Context sseContext = () -> List.of(new JacksonJsonHttpMessageConverter(rawMapper));
    private final BoundedStreamableServerTransportProvider transport = fixture.create(false, null,
            Duration.ofSeconds(30), CLOCK);
    private @Nullable String lastIssuedSessionId;

    @AfterEach
    void clearCaller() {
        SecurityContextHolder.clearContext();
    }

    private void start(McpStreamableServerSession... sessions) {
        Queue<McpStreamableServerSession> queue = new ArrayDeque<>(List.of(sessions));
        transport.setSessionFactory(_ -> new McpStreamableServerSession.McpStreamableServerSessionInit(
                queue.remove(), Mono.just(McpSchema.InitializeResult.builder(ProtocolVersions.MCP_2025_03_26,
                        McpSchema.ServerCapabilities.builder().tools(true).build(),
                        McpSchema.Implementation.builder("veridger-test", "1.0.0").build()).build())));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6683")
    @Test
    @DisplayName("MSC-01: list changes made before the listening stream opens are sent once it opens, once per list with the latest "
            + "params; other notifications are not kept")
    void changesBeforeTheStreamAreSentWhenItOpens() throws Exception {
        McpStreamableServerSession session = session("s-early");
        start(session);
        initialize();

        transport.notifyClients(TOOLS_CHANGED, Map.of("n", 1)).block();
        transport.notifyClients(McpSchema.METHOD_NOTIFICATION_MESSAGE, Map.of("level", "info")).block();
        transport.notifyClients(PROMPTS_CHANGED, null).block();
        transport.notifyClients(TOOLS_CHANGED, Map.of("n", 2)).block();
        transport.notifyClients(RESOURCES_CHANGED, null).block();
        verify(session, never()).sendNotification(anyString(), any());

        openListening(session);

        InOrder order = inOrder(session);
        order.verify(session).listeningStream(any());
        order.verify(session).sendNotification(TOOLS_CHANGED, Map.of("n", 2));
        order.verify(session).sendNotification(PROMPTS_CHANGED, null);
        order.verify(session).sendNotification(RESOURCES_CHANGED, null);
        verify(session, times(3)).sendNotification(anyString(), any());
        verify(session, never()).sendNotification(McpSchema.METHOD_NOTIFICATION_MESSAGE, Map.of("level", "info"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6684")
    @Test
    @DisplayName("MSC-01: a change sent on an open stream is not sent again when the stream is opened again; a stream opened with nothing "
            + "missed gets nothing")
    void aSentChangeIsNotRepeated() throws Exception {
        McpStreamableServerSession session = session("s-open");
        start(session);
        initialize();
        openListening(session);
        verify(session, never()).sendNotification(anyString(), any());

        transport.notifyClients(TOOLS_CHANGED, null).block();
        verify(session).sendNotification(TOOLS_CHANGED, null);

        session.releaseListeningStream();
        openListening(session);

        verify(session, times(1)).sendNotification(anyString(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6685")
    @Test
    @DisplayName("MSC-01: a change whose send fails, or that comes while the stream is released, is kept and sent on the next stream")
    void aFailedOrReleasedChangeIsKeptForTheNextStream() throws Exception {
        McpStreamableServerSession session = session("s-fail");
        when(session.sendNotification(TOOLS_CHANGED, Map.of("n", 1)))
                .thenReturn(Mono.error(new IllegalStateException("SSE stream already closed")))
                .thenReturn(Mono.empty());
        when(session.sendNotification(PROMPTS_CHANGED, null))
                .thenReturn(Mono.error(McpError.builder(McpSchema.ErrorCodes.INTERNAL_ERROR).message("gone").build()))
                .thenReturn(Mono.empty());
        start(session);
        initialize();
        openListening(session);

        transport.notifyClients(TOOLS_CHANGED, Map.of("n", 1)).block();
        transport.notifyClients(PROMPTS_CHANGED, null).block();
        session.releaseListeningStream();
        transport.notifyClients(RESOURCES_CHANGED, null).block();
        verify(session, times(1)).sendNotification(TOOLS_CHANGED, Map.of("n", 1));
        verify(session, times(1)).sendNotification(PROMPTS_CHANGED, null);
        verify(session, never()).sendNotification(RESOURCES_CHANGED, null);

        openListening(session);

        verify(session, times(2)).sendNotification(TOOLS_CHANGED, Map.of("n", 1));
        verify(session, times(2)).sendNotification(PROMPTS_CHANGED, null);
        verify(session, times(1)).sendNotification(RESOURCES_CHANGED, null);
        openListening(session);
        verify(session, times(5)).sendNotification(anyString(), any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6686")
    @Test
    @DisplayName("MSC-01: a missed change whose send fails on the new stream stays kept for the stream after it")
    void aMissedChangeThatFailsOnTheNewStreamStaysKept() throws Exception {
        McpStreamableServerSession session = session("s-refail");
        when(session.sendNotification(TOOLS_CHANGED, null))
                .thenReturn(Mono.error(new IllegalStateException("SSE stream already closed")))
                .thenReturn(Mono.empty());
        start(session);
        initialize();
        transport.notifyClients(TOOLS_CHANGED, null).block();

        openListening(session);
        verify(session, times(1)).sendNotification(TOOLS_CHANGED, null);
        openListening(session);
        verify(session, times(2)).sendNotification(TOOLS_CHANGED, null);
        openListening(session);
        verify(session, times(2)).sendNotification(TOOLS_CHANGED, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6687")
    @Test
    @DisplayName("MSC-01: a change that finds the stream of a revoked token family releases it and is kept; the stream opened again with "
            + "a live family gets it")
    void aChangeForARevokedStreamIsKeptForTheNextOne() throws Exception {
        McpStreamableServerSession session = session("s-revoked");
        start(session);
        fixture.liveFamilies(transport, "fam-live"::equals);
        actAs("fam-gone");
        initialize();
        openListening(session);
        SecurityContextHolder.clearContext();

        transport.notifyClients(TOOLS_CHANGED, null).block();
        verify(session).releaseListeningStream();
        verify(session, never()).sendNotification(anyString(), any());

        actAs("fam-live");
        openListening(session);
        verify(session).sendNotification(TOOLS_CHANGED, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6688")
    @Test
    @DisplayName("MSC-02: a stream that opens while a change is being sent on the old one waits for that send; when the send fails the "
            + "change goes to the new stream")
    void aStreamOpeningDuringAFailingSendGetsTheChange() throws Exception {
        McpStreamableServerSession session = session("s-race-send");
        start(session);
        initialize();
        openListening(session);
        AtomicInteger sends = new AtomicInteger();
        FutureTask<@Nullable Void> reopen = new FutureTask<>(() -> {
            openListening(session);
            return null;
        });
        when(session.sendNotification(TOOLS_CHANGED, null)).thenAnswer(_ -> Mono.defer(() -> {
            if (sends.incrementAndGet() > 1) {
                return Mono.empty();
            }
            // the client opens its stream again while the server is still sending on the old one, which fails
            awaitParked(Thread.ofPlatform().start(reopen));
            return Mono.error(new IllegalStateException("SSE stream already closed"));
        }));

        transport.notifyClients(TOOLS_CHANGED, null).block();
        reopen.get(DEADLINE.toSeconds(), TimeUnit.SECONDS);

        assertThat(sends).as("sent on the old stream, then on the new one").hasValue(2);
        verify(session, times(2)).listeningStream(any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6689")
    @Test
    @DisplayName("MSC-02: a change made while a stream is opening waits for the opening and is then sent on it, once")
    void aChangeDuringTheOpeningIsSentOnTheNewStream() throws Exception {
        AtomicBoolean listening = new AtomicBoolean();
        McpStreamableServerSession session = session("s-race-open", listening);
        start(session);
        initialize();
        FutureTask<@Nullable Void> change = new FutureTask<>(() -> transport.notifyClients(TOOLS_CHANGED, null).block());
        when(session.listeningStream(any())).thenAnswer(_ -> {
            awaitParked(Thread.ofPlatform().start(change));
            listening.set(true);
            return null;
        });

        openListening(session);
        change.get(DEADLINE.toSeconds(), TimeUnit.SECONDS);

        verify(session, times(1)).sendNotification(TOOLS_CHANGED, null);
    }

    /** Waits, without sleeping, until the thread is parked or blocked (on the stream lock of the session). */
    private static void awaitParked(Thread thread) {
        long end = System.nanoTime() + DEADLINE.toNanos();
        while (thread.getState() != Thread.State.WAITING && thread.getState() != Thread.State.BLOCKED
                && thread.getState() != Thread.State.TIMED_WAITING) {
            assertThat(thread.getState()).as("the other thread ended without waiting for the session")
                    .isNotEqualTo(Thread.State.TERMINATED);
            assertThat(System.nanoTime()).as("the other thread waits for the session before the deadline")
                    .isLessThan(end);
            Thread.onSpinWait();
        }
    }

    private static void actAs(String family) {
        SecurityContextHolder.getContext().setAuthentication(new OAuthCallerAuthentication(new AuthenticatedOAuthCaller(
                AuthorId.of("oauth:stream"), "oc_client", family, "mcp:tools")));
    }

    private void initialize() throws Exception {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + McpSchema.METHOD_INITIALIZE
                + "\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"stream-client\",\"version\":\"1.0\"}}}";
        MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        request.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        ServerResponse initResp = dispatch(request);
        assertThat(initResp.statusCode()).isEqualTo(HttpStatus.OK);
        lastIssuedSessionId = initResp.headers().getFirst(HttpHeaders.MCP_SESSION_ID);
    }

    private void openListening(McpStreamableServerSession session) throws Exception {
        MockHttpServletRequest get = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        get.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        String headerId = lastIssuedSessionId != null && lastIssuedSessionId.startsWith(session.getId())
                ? lastIssuedSessionId
                : session.getId();
        get.addHeader(HttpHeaders.MCP_SESSION_ID, headerId);
        get.setAsyncSupported(true);
        dispatch(get).writeTo(get, new MockHttpServletResponse(), sseContext);
    }

    private ServerResponse dispatch(MockHttpServletRequest servletRequest) throws Exception {
        ServerRequest request = ServerRequest.create(servletRequest, List.of(new StringHttpMessageConverter()));
        HandlerFunction<ServerResponse> handler = transport.getRouterFunction().route(request).orElseThrow();
        return handler.handle(request);
    }

    private static McpStreamableServerSession session(String id) {
        AtomicBoolean listening = new AtomicBoolean();
        McpStreamableServerSession session = session(id, listening);
        when(session.listeningStream(any())).thenAnswer(_ -> {
            listening.set(true);
            return null;
        });
        return session;
    }

    private static McpStreamableServerSession session(String id, AtomicBoolean listening) {
        McpStreamableServerSession session = mock(McpStreamableServerSession.class);
        when(session.getId()).thenReturn(id);
        when(session.closeGracefully()).thenReturn(Mono.empty());
        when(session.hasListeningStream()).thenAnswer(_ -> listening.get());
        doAnswer(_ -> {
            listening.set(false);
            return null;
        }).when(session).releaseListeningStream();
        when(session.sendNotification(anyString(), any())).thenReturn(Mono.empty());
        return session;
    }
}
