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
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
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
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.oauth.OAuthCallerAuthentication;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * OAP-10 (unit): before a notification or a keep-alive ping, the transport checks the token family of a listening
 * stream opened with an OAuth access token and releases the stream when the family is no longer live, or when the
 * check fails; a stream of a live family, and a stream opened with the static token, are sent to as before.
 */
class BoundedTransportOAuthStreamTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
    private static final String NOTIFICATION = "notifications/tools/list_changed";

    private final JsonMapper rawMapper = JsonMapper.builder().build();
    private final JacksonMcpJsonMapper mcpMapper = new JacksonMcpJsonMapper(rawMapper);
    private final ServerResponse.Context sseContext = () -> List.of(new JacksonJsonHttpMessageConverter(rawMapper));

    private BoundedStreamableServerTransportProvider transport;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (transport != null) {
            transport.closeGracefully().block();
            transport = null;
        }
    }

    private static void actAs(String family) {
        if (family == null) {
            SecurityContextHolder.clearContext();
            return;
        }
        SecurityContextHolder.getContext().setAuthentication(new OAuthCallerAuthentication(new AuthenticatedOAuthCaller(
                AuthorId.of("oauth:" + family), "oc_client", family, "mcp:tools offline_access")));
    }

    /** Opens a session as the caller of {@code family} (null: the static token) and its listening stream. */
    private void openListening(McpStreamableServerSession session, String family, int id) throws Exception {
        actAs(family);
        ServerResponse initResponse = dispatch(initRequest(id));
        assertThat(initResponse.statusCode()).isEqualTo(HttpStatus.OK);
        String issuedId = initResponse.headers().getFirst(HttpHeaders.MCP_SESSION_ID);
        MockHttpServletRequest get = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        get.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        get.addHeader(HttpHeaders.MCP_SESSION_ID, issuedId);
        get.setAsyncSupported(true);
        dispatch(get).writeTo(get, new MockHttpServletResponse(), sseContext);
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("OAP-10: a notification is not sent to the stream of a revoked family, which is released; streams of a live family and of the static token receive it")
    void notificationReleasesTheStreamOfARevokedFamily() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 4L, CLOCK);
        transport.useLiveFamilies(family -> !"fam-revoked".equals(family));
        McpStreamableServerSession revoked = listeningSession("s-revoked");
        McpStreamableServerSession live = listeningSession("s-live");
        McpStreamableServerSession hook = listeningSession("s-hook");
        installSequence(revoked, live, hook);
        openListening(revoked, "fam-revoked", 1);
        openListening(live, "fam-live", 2);
        openListening(hook, null, 3);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(revoked, never()).sendNotification(anyString(), any());
        verify(revoked).releaseListeningStream();
        verify(live).sendNotification(NOTIFICATION, Map.of());
        verify(hook).sendNotification(NOTIFICATION, Map.of());
        verify(live, never()).releaseListeningStream();
        verify(hook, never()).releaseListeningStream();
    }

    @Test
    @DisplayName("OAP-10: a failing family check releases the stream instead of sending to it")
    void failingCheckReleasesTheStream() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 4L, CLOCK);
        transport.useLiveFamilies(family -> {
            throw new IllegalStateException("database unavailable");
        });
        McpStreamableServerSession session = listeningSession("s-unknown");
        installSequence(session);
        openListening(session, "fam-unknown", 1);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(session, never()).sendNotification(anyString(), any());
        verify(session).releaseListeningStream();
    }

    @Test
    @DisplayName("OAP-10: the keep-alive ping releases the stream of a revoked family without pinging it")
    void keepAliveReleasesTheStreamOfARevokedFamily() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, Duration.ofMillis(25),
                Duration.ofSeconds(30), 4L, CLOCK);
        transport.useLiveFamilies(family -> false);
        McpStreamableServerSession session = listeningSession("s-keepalive");
        assertThat(session.hasListeningStream()).as("no stream before the GET").isFalse();
        installSequence(session);
        openListening(session, "fam-gone", 1);

        verify(session, timeout(10_000)).releaseListeningStream();
        verify(session, never()).sendRequest(eq("ping"), isNull(), ArgumentMatchers.<TypeRef<Object>>any());
    }

    @Test
    @DisplayName("OAP-10: with the token service the family check is its isFamilyLive with the access-token lifetime of the settings")
    void tokenServiceIsTheCheck() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 4L, CLOCK);
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        when(tokens.isFamilyLive("fam-a", Duration.ofMinutes(7))).thenReturn(false);
        LedgerMcpProperties properties = mock(LedgerMcpProperties.class);
        when(properties.oauth()).thenReturn(new LedgerMcpProperties.OAuth(true, null, null, null, false,
                LedgerMcpProperties.OAuth.DEFAULT_DCR_MAX_CLIENTS, Duration.ofMinutes(7), Duration.ofDays(30),
                Duration.ofMinutes(15), Duration.ofDays(7)));
        transport.useOAuthTokens(tokens, properties);
        McpStreamableServerSession session = listeningSession("s-service");
        installSequence(session);
        openListening(session, "fam-a", 1);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(tokens).isFamilyLive("fam-a", Duration.ofMinutes(7));
        verify(session).releaseListeningStream();
    }

    @Test
    @DisplayName("Shortening dynamic accessTokenTtl via OAuthEndpointPolicy keeps existing refresh-less SSE streams alive using the retention window")
    void dynamicAccessTokenTtlShorteningKeepsRefreshlessSseStreamAlive() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 4L, CLOCK);
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        OAuthEndpointPolicy endpointPolicy = mock(OAuthEndpointPolicy.class);
        Duration retentionWindow = Duration.ofHours(24);
        when(endpointPolicy.enabled()).thenReturn(true);
        when(endpointPolicy.existingTokenRetentionWindow()).thenReturn(retentionWindow);
        // Shortened dynamic TTL (1m) would have expired an existing 6h token, but retentionWindow (24h) keeps it live
        when(tokens.isFamilyLive("fam-no-refresh", retentionWindow)).thenReturn(true);
        when(tokens.isFamilyLive("fam-no-refresh", Duration.ofMinutes(1))).thenReturn(false);

        LedgerMcpProperties properties = mock(LedgerMcpProperties.class);
        when(properties.oauth()).thenReturn(new LedgerMcpProperties.OAuth(true, null, null, null, false,
                LedgerMcpProperties.OAuth.DEFAULT_DCR_MAX_CLIENTS, Duration.ofMinutes(1), Duration.ofDays(30),
                Duration.ofMinutes(15), Duration.ofDays(7)));
        StaticListableBeanFactory beans = new StaticListableBeanFactory(Map.of("endpointPolicy", endpointPolicy));
        transport.useOAuthTokens(tokens, properties, beans.getBeanProvider(OAuthEndpointPolicy.class));

        McpStreamableServerSession session = listeningSession("s-dynamic-ttl");
        installSequence(session);
        openListening(session, "fam-no-refresh", 1);

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        verify(tokens).isFamilyLive("fam-no-refresh", retentionWindow);
        verify(session, never()).releaseListeningStream();
    }

    @Test
    @DisplayName("MSC-07: a stream that the same caller opens with a new token family while the family of its earlier stream is checked is not released for the earlier family, and a later revocation of its own family still ends it")
    void aStreamOpenedDuringTheCheckOfTheEarlierOneKeepsItsOwnCheck() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofSeconds(30), 4L, CLOCK);
        Set<String> ended = ConcurrentHashMap.newKeySet();
        ended.add("fam-old");
        AtomicBoolean reopened = new AtomicBoolean();
        McpStreamableServerSession session = listeningSession("s-swap");
        installSequence(session);
        actAsCaller("fam-old");
        ServerResponse initResponse = dispatch(initRequest(1));
        assertThat(initResponse.statusCode()).isEqualTo(HttpStatus.OK);
        String issuedId = initResponse.headers().getFirst(HttpHeaders.MCP_SESSION_ID);
        getListening(issuedId);
        SecurityContextHolder.clearContext();
        FutureTask<Void> reopen = new FutureTask<>(() -> {
            try {
                actAsCaller("fam-new");
                getListening(issuedId);
                return null;
            } finally {
                SecurityContextHolder.clearContext();
            }
        });
        transport.useLiveFamilies(family -> {
            if ("fam-old".equals(family) && reopened.compareAndSet(false, true)) {
                // the client opens its stream again, with the token of its new family, while the old one is checked
                awaitEnded(Thread.ofPlatform().start(reopen));
            }
            return !ended.contains(family);
        });

        transport.notifyClients(NOTIFICATION, Map.of()).block();

        assertThat(reopened).isTrue();
        reopen.get(10, TimeUnit.SECONDS);
        verify(session, never()).releaseListeningStream();
        verify(session).sendNotification(NOTIFICATION, Map.of());

        ended.add("fam-new");
        transport.notifyClients(NOTIFICATION, Map.of("after", "revocation")).block();

        verify(session).releaseListeningStream();
        verify(session, never()).sendNotification(NOTIFICATION, Map.of("after", "revocation"));
    }

    /** Waits, without sleeping, until the thread has ended (the family check of the transport cannot throw). */
    private static void awaitEnded(Thread thread) {
        long end = System.nanoTime() + Duration.ofSeconds(10).toNanos();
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

    private void getListening(String sessionId) throws Exception {
        MockHttpServletRequest get = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
        get.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
        get.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
        get.setAsyncSupported(true);
        dispatch(get).writeTo(get, new MockHttpServletResponse(), sseContext);
    }

    private static McpStreamableServerSession listeningSession(String id) {
        McpStreamableServerSession session = mock(McpStreamableServerSession.class);
        when(session.getId()).thenReturn(id);
        when(session.closeGracefully()).thenReturn(Mono.empty());
        when(session.delete()).thenReturn(Mono.empty());
        when(session.accept(any(McpSchema.JSONRPCNotification.class))).thenReturn(Mono.empty());
        AtomicBoolean listening = new AtomicBoolean();
        when(session.hasListeningStream()).thenAnswer(invocation -> listening.get());
        when(session.listeningStream(any())).thenAnswer(invocation -> {
            listening.set(true);
            return null;
        });
        doAnswer(invocation -> {
            listening.set(false);
            return null;
        }).when(session).releaseListeningStream();
        when(session.sendNotification(anyString(), any())).thenReturn(Mono.empty());
        when(session.sendRequest(eq("ping"), isNull(), ArgumentMatchers.<TypeRef<Object>>any()))
                .thenReturn(Mono.empty());
        return session;
    }

    private void installSequence(McpStreamableServerSession... sessions) {
        Queue<McpStreamableServerSession> queue = new ArrayDeque<>(List.of(sessions));
        transport.setSessionFactory(initRequest -> new McpStreamableServerSession.McpStreamableServerSessionInit(
                queue.remove(), Mono.just(McpSchema.InitializeResult.builder(ProtocolVersions.MCP_2025_03_26,
                        McpSchema.ServerCapabilities.builder().tools(true).build(),
                        McpSchema.Implementation.builder("veridger-test", "1.0.0").build()).build())));
    }

    private ServerResponse dispatch(MockHttpServletRequest servletRequest) throws Exception {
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
