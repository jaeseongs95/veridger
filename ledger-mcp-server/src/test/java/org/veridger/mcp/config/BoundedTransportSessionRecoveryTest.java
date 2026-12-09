// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.HttpHeaders;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerSession;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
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
 * Verifies transparent OAuth MCP session recovery after restart or idle eviction while preserving cross-principal
 * isolation, revoked-family rejection, and {@code maxSessions} capacity bounds.
 */
class BoundedTransportSessionRecoveryTest {

    private static final String NOTIFICATION = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    private final JsonMapper rawMapper = JsonMapper.builder().build();
    private final JacksonMcpJsonMapper mcpMapper = new JacksonMcpJsonMapper(rawMapper);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);

    private BoundedStreamableServerTransportProvider transport;

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        if (transport != null) {
            transport.closeGracefully().block();
            transport = null;
        }
    }

    @Test
    @DisplayName("OAuth caller transparently recovers a missing session ID on POST and reuses it on subsequent calls")
    void oauthCallerRecoversMissingSessionAndReusesIt() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofMinutes(5), 2L, clock);
        McpStreamableServerSession recovered = mockSession("internal-1");
        McpStreamableServerSession.Factory factory = mock(McpStreamableServerSession.Factory.class);
        when(factory.startSession(any())).thenReturn(new McpStreamableServerSession.McpStreamableServerSessionInit(
                recovered, Mono.just(initResult())));
        transport.setSessionFactory(factory);
        transport.useLiveFamilies("fam-live"::equals);

        OAuthCallerAuthentication caller = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");
        SecurityContextHolder.getContext().setAuthentication(caller);

        String staleSessionId = "stale-session-from-before-restart";
        ServerResponse first = sendPost(staleSessionId, NOTIFICATION, caller);
        assertThat(first.statusCode().value()).isEqualTo(202);
        assertThat(transport.activeSessionCount()).isEqualTo(1);

        // Second request with the same stale session ID reuses the recovered session without calling startSession again
        ServerResponse second = sendPost(staleSessionId, NOTIFICATION, caller);
        assertThat(second.statusCode().value()).isEqualTo(202);
        verify(factory, times(1)).startSession(any());
    }

    @Test
    @DisplayName("Cross-principal session ID is never recovered and always returns 404")
    void crossPrincipalSessionRemainsIsolated() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofMinutes(5), 2L, clock);
        McpStreamableServerSession sessionA = mockSession("internal-a");
        McpStreamableServerSession.Factory factory = mock(McpStreamableServerSession.Factory.class);
        when(factory.startSession(any())).thenReturn(new McpStreamableServerSession.McpStreamableServerSessionInit(
                sessionA, Mono.just(initResult())));
        transport.setSessionFactory(factory);
        transport.useLiveFamilies(ignored -> true);

        OAuthCallerAuthentication callerA = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-a");
        OAuthCallerAuthentication callerB = oauthAuth("oauth:cccc2222dddd", "client-b", "fam-b");

        String sharedId = "session-owned-by-a";
        assertThat(sendPost(sharedId, NOTIFICATION, callerA).statusCode().value()).isEqualTo(202);
        assertThat(sendPost(sharedId, NOTIFICATION, callerB).statusCode().value()).isEqualTo(404);
    }

    @Test
    @DisplayName("Revoked OAuth token family is not recovered and maxSessions cap is enforced")
    void revokedFamilyAndCapacityCapAreEnforced() throws Exception {
        transport = new BoundedStreamableServerTransportProvider(mcpMapper, "/mcp", false, null,
                Duration.ofMinutes(5), 1L, clock);
        AtomicInteger counter = new AtomicInteger();
        McpStreamableServerSession.Factory factory = mock(McpStreamableServerSession.Factory.class);
        when(factory.startSession(any())).thenAnswer(inv -> {
            McpStreamableServerSession s = mockSession("internal-" + counter.incrementAndGet());
            return new McpStreamableServerSession.McpStreamableServerSessionInit(s, Mono.just(initResult()));
        });
        transport.setSessionFactory(factory);
        transport.useLiveFamilies("fam-live"::equals);

        // Revoked family -> 404
        OAuthCallerAuthentication revoked = oauthAuth("oauth:eeee3333ffff", "client-r", "fam-revoked");
        assertThat(sendPost("sid-revoked", NOTIFICATION, revoked).statusCode().value()).isEqualTo(404);
        assertThat(transport.activeSessionCount()).isZero();

        // Live family fills the single slot
        OAuthCallerAuthentication live = oauthAuth("oauth:aaaa1111bbbb", "client-a", "fam-live");
        assertThat(sendPost("sid-slot-1", NOTIFICATION, live).statusCode().value()).isEqualTo(202);
        assertThat(transport.activeSessionCount()).isEqualTo(1);

        // Second distinct session ID exceeds maxSessions=1 -> 404
        assertThat(sendPost("sid-slot-2", NOTIFICATION, live).statusCode().value()).isEqualTo(404);
        assertThat(transport.activeSessionCount()).isEqualTo(1);
    }

    private ServerResponse sendPost(String sessionId, String body, OAuthCallerAuthentication auth) throws Exception {
        SecurityContextHolder.getContext().setAuthentication(auth);
        MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        request.setUserPrincipal(auth);
        request.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
        request.addHeader(HttpHeaders.MCP_SESSION_ID, sessionId);
        request.setContentType(MediaType.APPLICATION_JSON_VALUE);
        request.setContent(body.getBytes(StandardCharsets.UTF_8));
        ServerRequest serverRequest = ServerRequest.create(request, List.of(new StringHttpMessageConverter()));
        HandlerFunction<ServerResponse> handler = transport.getRouterFunction().route(serverRequest).orElseThrow();
        return handler.handle(serverRequest);
    }

    private static OAuthCallerAuthentication oauthAuth(String author, String clientId, String familyId) {
        return new OAuthCallerAuthentication(new AuthenticatedOAuthCaller(
                AuthorId.of(author), clientId, familyId, "mcp:tools"));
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
