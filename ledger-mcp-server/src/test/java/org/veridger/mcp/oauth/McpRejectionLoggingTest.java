// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.AfterEach;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.unit.DataSize;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.config.McpSessions;
import org.veridger.mcp.config.RecoverableSessionIds;
import io.modelcontextprotocol.spec.HttpHeaders;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.web.servlet.function.ServerRequest;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.security.AgentTokenProvider;
import org.veridger.mcp.security.McpHttpExceptionAdvice;
import org.veridger.mcp.support.CapturedLog;
import org.veridger.mcp.support.TestMcpProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies that MCP bearer authentication, 401 challenges, OAuth token rejections, and 404 session rejections
 * emit concise reason-code logs without leaking raw tokens, secrets, or session IDs.
 */
@VeridgerKind("UNIT")
@CapturedLog.Of(value = {McpBearerAuthenticationProvider.class, OAuthBearerEntryPoint.class, McpHttpExceptionAdvice.class,
        BoundedStreamableServerTransportProvider.class}, level = Level.INFO)
class McpRejectionLoggingTest {

    private final List<AnnotationConfigApplicationContext> opened = new ArrayList<>();

    @AfterEach
    void close() {
        opened.forEach(AnnotationConfigApplicationContext::close);
    }

    /** The provider as a container puts it together with these stand-ins. */
    private McpBearerAuthenticationProvider provider(AgentTokenProvider agentTokens, OAuthEndpointPolicy policy,
            OAuthTokenService oauthTokens) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        opened.add(context);
        context.registerBean(AgentTokenProvider.class, () -> agentTokens);
        context.registerBean(OAuthEndpointPolicy.class, () -> policy);
        context.registerBean(OAuthTokenService.class, () -> oauthTokens);
        context.register(McpBearerAuthenticationProvider.class);
        context.refresh();
        return context.getBean(McpBearerAuthenticationProvider.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6893")
    @Test
    @DisplayName("McpBearerAuthenticationProvider logs rejection reason codes without raw token values")
    void bearerAuthRejectionsLogReasonOnly(CapturedLog log) {
        AgentTokenProvider agentTokens = mock(AgentTokenProvider.class);
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        OAuthTokenService oauthTokens = mock(OAuthTokenService.class);
        when(policy.enabled()).thenReturn(true);
        when(policy.tokenPolicy()).thenReturn(TokenPolicy.of("https://issuer.example", "https://issuer.example/mcp",
                Duration.ofMinutes(15), Duration.ofDays(30)));

        McpBearerAuthenticationProvider provider = provider(agentTokens, policy, oauthTokens);

        String fakeJwt = "eyJhbGciOiJFZERTQSJ9.eyJzdWIiOiJvYXV0aDphYmMxMjMifQ.c2VjcmV0X3NpZ25hdHVyZV92YWx1ZQ";
        when(oauthTokens.authenticateAccessToken(any(), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> provider.authenticate(new BearerTokenAuthenticationToken(fakeJwt)))
                .isInstanceOf(BadCredentialsException.class);

        when(oauthTokens.authenticateAccessToken(any(), any())).thenReturn(Optional.of(
                new AuthenticatedOAuthCaller(AuthorId.of("oauth:abc123def456"), "client-1", "fam-1", "offline_access")));
        assertThatThrownBy(() -> provider.authenticate(new BearerTokenAuthenticationToken(fakeJwt)))
                .isInstanceOf(OAuth2AuthenticationException.class);

        String secretStatic = "super-secret-static-agent-token-9999";
        when(agentTokens.authenticate(any())).thenThrow(new BadCredentialsException("bad static"));
        assertThatThrownBy(() -> provider.authenticate(new BearerTokenAuthenticationToken(secretStatic)))
                .isInstanceOf(BadCredentialsException.class);

        List<String> messages = log.messages();
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("reason=invalid_access_token"));
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("reason=insufficient_scope"));
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("reason=invalid_static_token"));
        assertThat(messages).noneMatch(msg -> msg.contains(fakeJwt) || msg.contains(secretStatic));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6894")
    @Test
    @DisplayName("McpBearerAuthenticationProvider rejects CI tokens (vdc_/vdu_) immediately without invoking AgentTokenProvider or OAuth services and logs ci_token_forbidden_on_mcp")
    void bearerAuthBlocksCiTokensEarlyWithoutCallingAgentTokens(CapturedLog log) {
        AgentTokenProvider agentTokens = mock(AgentTokenProvider.class);
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        OAuthTokenService oauthTokens = mock(OAuthTokenService.class);
        when(agentTokens.authenticate(any())).thenThrow(new BadCredentialsException("bad static"));

        McpBearerAuthenticationProvider provider = provider(agentTokens, policy, oauthTokens);

        String exchangeToken = "vdc_secret_oidc_exchange_token_value_12345";
        String uploadToken = "vdu_secret_ci_upload_token_value_67890";

        assertThatThrownBy(() -> provider.authenticate(new BearerTokenAuthenticationToken(exchangeToken)))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> provider.authenticate(new BearerTokenAuthenticationToken(uploadToken)))
                .isInstanceOf(BadCredentialsException.class);

        verifyNoInteractions(agentTokens, policy, oauthTokens);

        List<String> messages = log.messages();
        assertThat(messages).hasSize(2).allSatisfy(msg -> assertThat(msg)
                .contains("reason=ci_token_forbidden_on_mcp")
                .doesNotContain("invalid_static_token")
                .doesNotContain(exchangeToken)
                .doesNotContain(uploadToken));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6896")
    @Test
    @DisplayName("The token endpoint logs rejected token requests without secrets or tokens")
    void tokenEndpointLogsRejectionWithoutSecrets(CapturedLog log) throws Exception {
        OAuthTokenService oauthTokens = OAuthEndpoints.knowingEveryClient();
        when(oauthTokens.exchange(any())).thenReturn(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));

        // the endpoint names the refusal and the one handler of HTTP errors logs it
        try (OAuthEndpoints endpoints = OAuthEndpoints.of(OAuthEndpoints.policy(), oauthTokens)) {
            assertThat(endpoints.post("/oauth/token", Map.of("grant_type", "refresh_token", "refresh_token",
                    "secret-refresh-token-value-12345", "client_secret", "secret-client-credential-67890"), null)
                    .getStatus()).isEqualTo(400);
        }

        List<String> messages = log.messages();
        assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("grant_type=refresh_token")
                .contains("error=invalid_grant"));
        assertThat(messages).noneMatch(msg -> msg.contains("secret-refresh-token-value-12345")
                || msg.contains("secret-client-credential-67890"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6897")
    @Test
    @DisplayName("BoundedStreamableServerTransportProvider logs 404 session rejection without raw session ID")
    void transportLogsSessionNotFoundWithoutSessionId(CapturedLog log) throws Exception {
        JsonMapper rawMapper = JsonMapper.builder().build();
        McpServerStreamableHttpProperties streamable = new McpServerStreamableHttpProperties();
        streamable.setMcpEndpoint("/mcp");
        LedgerMcpProperties mcpProps = TestMcpProperties.of("test-token-0123456789", List.of("127.0.0.1"),
                List.of(), DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ZERO);
        Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("transport",
                Map.of("spring.ai.mcp.server.protocol", "STREAMABLE")));
        context.registerBean("mcpServerJsonMapper", JsonMapper.class, () -> rawMapper);
        context.registerBean(McpServerStreamableHttpProperties.class, () -> streamable);
        context.registerBean(LedgerMcpProperties.class, () -> mcpProps);
        context.registerBean(Clock.class, () -> clock);
        context.registerBean(LedgerIdConfiguration.RANDOM, SecureRandom.class, () -> new SecureRandom());
        context.registerBean(OAuthTokenService.class, () -> mock(OAuthTokenService.class));
        context.registerBean(OAuthEndpointPolicy.class, () -> mock(OAuthEndpointPolicy.class));
        context.register(McpSessions.class, RecoverableSessionIds.class, BoundedStreamableServerTransportProvider.class);
        context.refresh();
        BoundedStreamableServerTransportProvider transport =
                context.getBean(BoundedStreamableServerTransportProvider.class);
        try {
            String rawSessionId = "secret-session-id-99887766";
            MockHttpServletRequest request = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
            request.addHeader("Accept", MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.TEXT_EVENT_STREAM_VALUE);
            request.addHeader(HttpHeaders.MCP_SESSION_ID, rawSessionId);
            request.setContentType(MediaType.APPLICATION_JSON_VALUE);
            request.setContent("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}".getBytes());

            ServerRequest postReq = ServerRequest.create(request, List.of(new StringHttpMessageConverter()));
            assertThat(transport.getRouterFunction().route(postReq).orElseThrow().handle(postReq).statusCode().value())
                    .isEqualTo(404);

            MockHttpServletRequest getHttp = new MockHttpServletRequest(HttpMethod.GET.name(), "/mcp");
            getHttp.addHeader("Accept", MediaType.TEXT_EVENT_STREAM_VALUE);
            getHttp.addHeader(HttpHeaders.MCP_SESSION_ID, rawSessionId);
            ServerRequest getReq = ServerRequest.create(getHttp, List.of(new StringHttpMessageConverter()));
            assertThat(transport.getRouterFunction().route(getReq).orElseThrow().handle(getReq).statusCode().value())
                    .isEqualTo(404);

            MockHttpServletRequest delHttp = new MockHttpServletRequest(HttpMethod.DELETE.name(), "/mcp");
            delHttp.addHeader(HttpHeaders.MCP_SESSION_ID, rawSessionId);
            ServerRequest delReq = ServerRequest.create(delHttp, List.of(new StringHttpMessageConverter()));
            assertThat(transport.getRouterFunction().route(delReq).orElseThrow().handle(delReq).statusCode().value())
                    .isEqualTo(404);

            List<String> messages = log.messages();
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                    .contains("method=POST").contains("status=404").contains("reason=session_not_found"));
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                    .contains("method=GET").contains("status=404").contains("reason=session_not_found"));
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                    .contains("method=DELETE").contains("status=404").contains("reason=session_not_found"));
            assertThat(messages).noneMatch(msg -> msg.contains(rawSessionId));
        } finally {
            transport.closeGracefully().block();
            context.close();
        }
    }
}
