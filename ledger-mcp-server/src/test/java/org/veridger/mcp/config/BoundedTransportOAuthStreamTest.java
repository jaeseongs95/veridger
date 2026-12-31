// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.spec.HttpHeaders;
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
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.mockito.ArgumentMatchers;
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
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
import org.veridger.testing.Waits;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * OAP-10 (unit): before a notification or a keep-alive ping, the transport checks the token family of a listening
 * stream opened with an OAuth access token and releases the stream when the family is no longer live, or when the
 * check fails; a stream of a live family, and a stream opened with the static token, are sent to as before.
 */
@VeridgerKind("UNIT")
class BoundedTransportOAuthStreamTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    private static final String NOTIFICATION = "notifications/tools/list_changed";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    @RegisterExtension
    private final TransportFixture fixture = new TransportFixture(rawMapper);
    private final ServerResponse.Context sseContext = () -> List.of(new JacksonJsonHttpMessageConverter(rawMapper));

    @AfterEach
    void clearCaller() {
        SecurityContextHolder.clearContext();
    }

    private static void actAs(@Nullable String family) {
        if (family == null) {
            SecurityContextHolder.clearContext();
            return;
        }
        SecurityContextHolder.getContext().setAuthentication(new OAuthCallerAuthentication(new AuthenticatedOAuthCaller(
                AuthorId.of("oauth:" + family), "oc_client", family, "mcp:tools offline_access")));
    }

    /**
     * Opens the next session of the transport as the caller of {@code family} (null: the static token), and its
     * listening stream.
     */
    private void openListening(BoundedStreamableServerTransportProvider transport, @Nullable String family, int id)
            throws Exception {
        actAs(family);
        getListening(transport, initialize(transport, id));
        SecurityContextHolder.clearContext();
    }

    /** Opens the next session of the transport as the current caller and answers its session ID. */
    private static String initialize(BoundedStreamableServerTransportProvider transport, int id) throws Exception {
        ServerResponse initResponse = dispatch(transport, initRequest(id));
        assertThat(initResponse.statusCode()).isEqualTo(HttpStatus.OK);
        return Objects.requireNonNull(initResponse.headers().getFirst(HttpHeaders.MCP_SESSION_ID));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6690")
    @Test
    @DisplayName("OAP-10: a notification is not sent to the stream of a revoked family, which is released; streams of a live family and "
            + "of the static token receive it")
    void notificationReleasesTheStreamOfARevokedFamily() throws Exception {
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), CLOCK);
        fixture.liveFamilies(transport, family -> !"fam-revoked".equals(family));
        McpStreamableServerSession revoked = listeningSession("s-revoked");
        McpStreamableServerSession live = listeningSession("s-live");
        McpStreamableServerSession hook = listeningSession("s-hook");
        installSequence(transport, revoked, live, hook);
        openListening(transport, "fam-revoked", 1);
        openListening(transport, "fam-live", 2);
        openListening(transport, null, 3);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(revoked, never()).sendNotification(anyString(), any());
        verify(revoked).releaseListeningStream();
        verify(live).sendNotification(NOTIFICATION, Map.of());
        verify(hook).sendNotification(NOTIFICATION, Map.of());
        verify(live, never()).releaseListeningStream();
        verify(hook, never()).releaseListeningStream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6691")
    @Test
    @DisplayName("OAP-10: a failing family check releases the stream instead of sending to it")
    void failingCheckReleasesTheStream() throws Exception {
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), CLOCK);
        fixture.liveFamilies(transport, _ -> {
            throw new IllegalStateException("database unavailable");
        });
        McpStreamableServerSession session = listeningSession("s-unknown");
        installSequence(transport, session);
        openListening(transport, "fam-unknown", 1);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(session, never()).sendNotification(anyString(), any());
        verify(session).releaseListeningStream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6692")
    @Test
    @DisplayName("OAP-10: the keep-alive ping releases the stream of a revoked family without pinging it")
    void keepAliveReleasesTheStreamOfARevokedFamily() throws Exception {
        BoundedStreamableServerTransportProvider transport = fixture.create(false, Duration.ofMillis(25),
                Duration.ofSeconds(30), CLOCK);
        fixture.liveFamilies(transport, _ -> false);
        McpStreamableServerSession session = listeningSession("s-keepalive");
        assertThat(session.hasListeningStream()).as("no stream before the GET").isFalse();
        installSequence(transport, session);
        openListening(transport, "fam-gone", 1);

        verify(session, timeout(Waits.STUCK.toMillis())).releaseListeningStream();
        verify(session, never()).sendRequest(eq("ping"), isNull(), ArgumentMatchers.any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8369")
    @Test
    @DisplayName("OAP-10: a stream that opens while a keep-alive round checks the families is not pinged before its own family is checked")
    void aStreamOpenedDuringAKeepAliveRoundIsNotPingedUnchecked() throws Exception {
        BoundedStreamableServerTransportProvider transport = fixture.create(false, Duration.ofMillis(25),
                Duration.ofSeconds(30), CLOCK);
        McpStreamableServerSession live = listeningSession("s-round-live");
        McpStreamableServerSession late = listeningSession("s-round-late");
        installSequence(transport, live, late);
        actAs("fam-live");
        String liveId = initialize(transport, 1);
        actAs("fam-gone");
        String lateId = initialize(transport, 2);
        SecurityContextHolder.clearContext();
        FutureTask<@Nullable Void> open = new FutureTask<>(() -> {
            try {
                actAs("fam-gone");
                getListening(transport, lateId);
                return null;
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
        AtomicBoolean opened = new AtomicBoolean();
        fixture.liveFamilies(transport, family -> {
            if ("fam-live".equals(family) && opened.compareAndSet(false, true)) {
                // the second stream opens after the round has looked at the streams and before it pings them
                awaitEnded(Thread.ofPlatform().start(open));
            }
            return "fam-live".equals(family);
        });

        actAs("fam-live");
        getListening(transport, liveId);
        SecurityContextHolder.clearContext();

        verify(late, timeout(Waits.STUCK.toMillis())).releaseListeningStream();
        open.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS);
        verify(late, never()).sendRequest(eq("ping"), isNull(), ArgumentMatchers.any());
        verify(live, timeout(Waits.STUCK.toMillis()).atLeastOnce()).sendRequest(eq("ping"), isNull(), ArgumentMatchers.any());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8089")
    @Test
    @DisplayName("with the keep-alive pings off, the idle sweep releases the stream of a revoked family although nothing is sent to it")
    void withoutPingsTheSweepReleasesTheStreamOfARevokedFamily() throws Exception {
        // the sweep runs at a quarter of the idle timeout; the clock stands still, so no session is idle
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofMillis(200), CLOCK);
        fixture.liveFamilies(transport, family -> !"fam-gone".equals(family));
        McpStreamableServerSession revoked = listeningSession("s-silent");
        McpStreamableServerSession live = listeningSession("s-silent-live");
        installSequence(transport, live, revoked);
        openListening(transport, "fam-live", 1);
        openListening(transport, "fam-gone", 2);

        verify(revoked, timeout(Waits.STUCK.toMillis())).releaseListeningStream();
        verify(live, never()).releaseListeningStream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6693")
    @Test
    @DisplayName("OAP-10: the family check is the liveFamilies of the token service with the existing-token lifetime of the OAuth policy")
    void tokenServiceIsTheCheck() throws Exception {
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        when(tokens.liveFamilies(Set.of("fam-a"), Duration.ofMinutes(7))).thenReturn(Set.of());
        OAuthEndpointPolicy endpointPolicy = oauthPolicy(OAuthOperationalState.ON, Duration.ofMinutes(7));
        BoundedStreamableServerTransportProvider transport = transportWith(tokens, endpointPolicy);
        McpStreamableServerSession session = listeningSession("s-service");
        installSequence(transport, session);
        openListening(transport, "fam-a", 1);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(tokens).liveFamilies(Set.of("fam-a"), Duration.ofMinutes(7));
        verify(session).releaseListeningStream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6890")
    @Test
    @DisplayName("OAP-10: with OAuth OFF at runtime no family is live: the stream of an OAuth family is released without asking the token "
            + "service, the stream of the static token still receives")
    void oauthOffReleasesEveryFamilyStream() throws Exception {
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        when(tokens.isFamilyLive(anyString(), any())).thenReturn(true);
        BoundedStreamableServerTransportProvider transport = transportWith(tokens,
                oauthPolicy(OAuthOperationalState.OFF, Duration.ofHours(24)));
        McpStreamableServerSession oauthStream = listeningSession("s-oauth");
        McpStreamableServerSession hook = listeningSession("s-static");
        installSequence(transport, oauthStream, hook);
        openListening(transport, "fam-live", 1);
        openListening(transport, null, 2);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(oauthStream, never()).sendNotification(anyString(), any());
        verify(oauthStream).releaseListeningStream();
        verify(hook).sendNotification(NOTIFICATION, Map.of());
        verifyNoInteractions(tokens);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6694")
    @Test
    @DisplayName("Shortening dynamic accessTokenTtl via OAuthEndpointPolicy keeps existing refresh-less SSE streams alive using the "
            + "retention window")
    void dynamicAccessTokenTtlShorteningKeepsRefreshlessSseStreamAlive() throws Exception {
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        Duration retentionWindow = Duration.ofHours(24);
        // Shortened dynamic TTL (1m) would have expired an existing 6h token, but retentionWindow (24h) keeps it live
        when(tokens.liveFamilies(Set.of("fam-no-refresh"), retentionWindow)).thenReturn(Set.of("fam-no-refresh"));
        when(tokens.liveFamilies(Set.of("fam-no-refresh"), Duration.ofMinutes(1))).thenReturn(Set.of());
        BoundedStreamableServerTransportProvider transport = transportWith(tokens,
                oauthPolicy(OAuthOperationalState.ON, retentionWindow));

        McpStreamableServerSession session = listeningSession("s-dynamic-ttl");
        installSequence(transport, session);
        openListening(transport, "fam-no-refresh", 1);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(tokens).liveFamilies(Set.of("fam-no-refresh"), retentionWindow);
        verify(session, never()).releaseListeningStream();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8339")
    @Test
    @DisplayName("one notification asks the token service once about the families of all listening streams, each family once, and "
            + "releases exactly the streams of the families that are not live")
    void oneRoundAsksOnceForAllStreams() throws Exception {
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        Set<String> families = Set.of("fam-a", "fam-b", "fam-c");
        when(tokens.liveFamilies(families, Duration.ofHours(24))).thenReturn(Set.of("fam-a", "fam-c"));
        BoundedStreamableServerTransportProvider transport = transportWith(tokens,
                oauthPolicy(OAuthOperationalState.ON, Duration.ofHours(24)));
        McpStreamableServerSession first = listeningSession("s-a");
        McpStreamableServerSession ended = listeningSession("s-b");
        McpStreamableServerSession third = listeningSession("s-c");
        McpStreamableServerSession sameFamily = listeningSession("s-a-again");
        installSequence(transport, first, ended, third, sameFamily);
        openListening(transport, "fam-a", 1);
        openListening(transport, "fam-b", 2);
        openListening(transport, "fam-c", 3);
        openListening(transport, "fam-a", 4);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(tokens).liveFamilies(families, Duration.ofHours(24));
        verifyNoMoreInteractions(tokens);
        verify(ended).releaseListeningStream();
        verify(ended, never()).sendNotification(anyString(), any());
        for (McpStreamableServerSession live : List.of(first, third, sameFamily)) {
            verify(live).sendNotification(NOTIFICATION, Map.of());
            verify(live, never()).releaseListeningStream();
        }
    }

    /** A transport whose family check is the given token service and OAuth policy. */
    private BoundedStreamableServerTransportProvider transportWith(OAuthTokenService tokens,
            OAuthEndpointPolicy endpointPolicy) {
        return fixture.closedAfterTest(TransportFixture.transport(rawMapper,
                TransportFixture.streamable(false, null),
                TransportFixture.settings(TransportFixture.SECRET, Duration.ofSeconds(30)), CLOCK, tokens,
                endpointPolicy));
    }

    /** An OAuth policy in the given runtime state whose existing tokens live for {@code retentionWindow}. */
    private static OAuthEndpointPolicy oauthPolicy(OAuthOperationalState state, Duration retentionWindow) {
        OAuthEndpointPolicy endpointPolicy = mock(OAuthEndpointPolicy.class);
        when(endpointPolicy.enabled()).thenReturn(true);
        when(endpointPolicy.effectiveState()).thenReturn(state);
        when(endpointPolicy.existingTokenRetentionWindow()).thenReturn(retentionWindow);
        return endpointPolicy;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6695")
    @Test
    @DisplayName("MSC-07: a stream that the same caller opens with a new token family while the family of its earlier stream is checked "
            + "is not released for the earlier family, and a later revocation of its own family still ends it")
    void aStreamOpenedDuringTheCheckOfTheEarlierOneKeepsItsOwnCheck() throws Exception {
        BoundedStreamableServerTransportProvider transport = fixture.create(false, null, Duration.ofSeconds(30), CLOCK);
        Set<String> ended = ConcurrentHashMap.newKeySet();
        ended.add("fam-old");
        AtomicBoolean reopened = new AtomicBoolean();
        McpStreamableServerSession session = listeningSession("s-swap");
        installSequence(transport, session);
        actAsCaller("fam-old");
        ServerResponse initResponse = dispatch(transport, initRequest(1));
        assertThat(initResponse.statusCode()).isEqualTo(HttpStatus.OK);
        String issuedId = Objects.requireNonNull(initResponse.headers().getFirst(HttpHeaders.MCP_SESSION_ID));
        getListening(transport, issuedId);
        SecurityContextHolder.clearContext();
        FutureTask<@Nullable Void> reopen = new FutureTask<>(() -> {
            try {
                actAsCaller("fam-new");
                getListening(transport, issuedId);
                return null;
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
        fixture.liveFamilies(transport, family -> {
            if ("fam-old".equals(family) && reopened.compareAndSet(false, true)) {
                // the client opens its stream again, with the token of its new family, while the old one is checked
                awaitEnded(Thread.ofPlatform().start(reopen));
            }
            return !ended.contains(family);
        });

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        assertThat(reopened).isTrue();
        reopen.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS);
        verify(session, never()).releaseListeningStream();
        verify(session).sendNotification(NOTIFICATION, Map.of());

        ended.add("fam-new");
        transport.notifyClients(NOTIFICATION, Map.of("after", "revocation")).block();

        verify(session).releaseListeningStream();
        verify(session, never()).sendNotification(NOTIFICATION, Map.of("after", "revocation"));
    }

    /** Waits, without sleeping, until the thread has ended (the family check of the transport cannot throw). */
    private static void awaitEnded(Thread thread) {
        long end = System.nanoTime() + Waits.STUCK.toNanos();
        while (thread.getState() != Thread.State.TERMINATED) {
            assertThat(System.nanoTime()).as("the other thread ends before the deadline").isLessThan(end);
            Thread.onSpinWait();
        }
    }

    /** One caller (one author) with an access token of {@code family}. */
    private static void actAsCaller(String family) {
        SecurityContextHolder.getContext().setAuthentication(new OAuthCallerAuthentication(new AuthenticatedOAuthCaller(
                AuthorId.of("oauth:swap"), "oc_client", family, "mcp:tools")));
    }

    private void getListening(BoundedStreamableServerTransportProvider transport, String sessionId) throws Exception {
        MockHttpServletRequest get = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        get.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        get.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
        get.setAsyncSupported(true);
        dispatch(transport, get).writeTo(get, new MockHttpServletResponse(), sseContext);
    }

    private static McpStreamableServerSession listeningSession(String id) {
        McpStreamableServerSession session = mock(McpStreamableServerSession.class);
        when(session.getId()).thenReturn(id);
        when(session.closeGracefully()).thenReturn(Mono.empty());
        when(session.delete()).thenReturn(Mono.empty());
        when(session.accept(any(McpSchema.JSONRPCNotification.class))).thenReturn(Mono.empty());
        AtomicBoolean listening = new AtomicBoolean();
        when(session.hasListeningStream()).thenAnswer(_ -> listening.get());
        when(session.listeningStream(any())).thenAnswer(_ -> {
            listening.set(true);
            return null;
        });
        doAnswer(_ -> {
            listening.set(false);
            return null;
        }).when(session).releaseListeningStream();
        when(session.sendNotification(anyString(), any())).thenReturn(Mono.empty());
        when(session.sendRequest(eq("ping"), isNull(), ArgumentMatchers.any()))
                .thenReturn(Mono.empty());
        return session;
    }

    private static void installSequence(BoundedStreamableServerTransportProvider transport,
            McpStreamableServerSession... sessions) {
        Queue<McpStreamableServerSession> queue = new ArrayDeque<>(List.of(sessions));
        transport.setSessionFactory(_ -> new McpStreamableServerSession.McpStreamableServerSessionInit(
                queue.remove(), Mono.just(McpSchema.InitializeResult.builder(ProtocolVersions.MCP_2025_03_26,
                        McpSchema.ServerCapabilities.builder().tools(true).build(),
                        McpSchema.Implementation.builder("veridger-test", "1.0.0").build()).build())));
    }

    private static ServerResponse dispatch(BoundedStreamableServerTransportProvider transport,
            MockHttpServletRequest servletRequest) throws Exception {
        ServerRequest request = ServerRequest.create(servletRequest, List.of(new StringHttpMessageConverter()));
        HandlerFunction<ServerResponse> handler = transport.getRouterFunction().route(request).orElseThrow();
        return handler.handle(request);
    }

    private static MockHttpServletRequest initRequest(int id) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + McpSchema.METHOD_INITIALIZE
                + "\",\"params\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"stream-client\",\"version\":\"1.0\"}}}";
        MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        request.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        return request;
    }
}
