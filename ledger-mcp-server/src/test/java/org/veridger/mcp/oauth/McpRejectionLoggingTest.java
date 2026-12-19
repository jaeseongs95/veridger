// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.util.unit.DataSize;
import org.veridger.mcp.config.LedgerMcpProperties;
import io.modelcontextprotocol.spec.HttpHeaders;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenError;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.domain.value.AuthorId;
import org.veridger.mcp.config.BoundedStreamableServerTransportProvider;
import org.veridger.mcp.security.AgentTokenProvider;
import org.veridger.mcp.support.TestMcpProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies that MCP bearer authentication, 401 challenges, OAuth token rejections, and 404 session rejections
 * emit concise reason-code logs without leaking raw tokens, secrets, or session IDs.
 */
@Isolated("captures the shared logs of the bearer authentication, the OAuth entry point, the token endpoint and the transport")
class McpRejectionLoggingTest {

    private final List<Logger> loggers = List.of(
            (Logger) LoggerFactory.getLogger(McpBearerAuthenticationProvider.class),
            (Logger) LoggerFactory.getLogger(OAuthBearerEntryPoint.class),
            (Logger) LoggerFactory.getLogger(OAuthTokenController.class),
            (Logger) LoggerFactory.getLogger(BoundedStreamableServerTransportProvider.class));
    private ListAppender<ILoggingEvent> appender;
    private Map<Logger, Level> previousLevels;

    @BeforeEach
    void attachAppender() {
        appender = new ListAppender<>();
        appender.start();
        previousLevels = new LinkedHashMap<>();
        loggers.forEach(logger -> {
            previousLevels.put(logger, logger.getLevel());
            logger.setLevel(Level.INFO);
            logger.addAppender(appender);
        });
    }

    @AfterEach
    void detachAppender() {
        loggers.forEach(logger -> {
            logger.detachAppender(appender);
            logger.setLevel(previousLevels.get(logger));
        });
        appender.stop();
    }

    @Test
    @DisplayName("McpBearerAuthenticationProvider logs rejection reason codes without raw token values")
    void bearerAuthRejectionsLogReasonOnly() {
        AgentTokenProvider agentTokens = mock(AgentTokenProvider.class);
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        OAuthTokenService oauthTokens = mock(OAuthTokenService.class);
        when(policy.enabled()).thenReturn(true);
        when(policy.tokenPolicy()).thenReturn(new TokenPolicy("https://issuer.example", "https://issuer.example/mcp",
                Duration.ofMinutes(15), Duration.ofDays(30)));

        McpBearerAuthenticationProvider provider = new McpBearerAuthenticationProvider(agentTokens, policy, oauthTokens);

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

        List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("reason=invalid_access_token"));
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("reason=insufficient_scope"));
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("reason=invalid_static_token"));
        assertThat(messages).noneMatch(msg -> msg.contains(fakeJwt) || msg.contains(secretStatic));
    }

    @Test
    @DisplayName("McpBearerAuthenticationProvider rejects CI tokens (vdc_/vdu_) immediately without invoking AgentTokenProvider or OAuth services and logs ci_token_forbidden_on_mcp")
    void bearerAuthBlocksCiTokensEarlyWithoutCallingAgentTokens() {
        AgentTokenProvider agentTokens = mock(AgentTokenProvider.class);
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        OAuthTokenService oauthTokens = mock(OAuthTokenService.class);
        when(agentTokens.authenticate(any())).thenThrow(new BadCredentialsException("bad static"));

        McpBearerAuthenticationProvider provider = new McpBearerAuthenticationProvider(agentTokens, policy, oauthTokens);

        String exchangeToken = "vdc_secret_oidc_exchange_token_value_12345";
        String uploadToken = "vdu_secret_ci_upload_token_value_67890";

        assertThatThrownBy(() -> provider.authenticate(new BearerTokenAuthenticationToken(exchangeToken)))
                .isInstanceOf(BadCredentialsException.class);
        assertThatThrownBy(() -> provider.authenticate(new BearerTokenAuthenticationToken(uploadToken)))
                .isInstanceOf(BadCredentialsException.class);

        verifyNoInteractions(agentTokens, policy, oauthTokens);

        List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).hasSize(2).allSatisfy(msg -> assertThat(msg)
                .contains("reason=ci_token_forbidden_on_mcp")
                .doesNotContain("invalid_static_token")
                .doesNotContain(exchangeToken)
                .doesNotContain(uploadToken));
    }

    @Test
    @DisplayName("OAuthBearerEntryPoint logs missing vs failed bearer challenge without Authorization header")
    void entryPointLogsChallengeReasonOnly() {
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        when(policy.enabled()).thenReturn(false);
        OAuthBearerEntryPoint entryPoint = new OAuthBearerEntryPoint(policy);

        MockHttpServletRequest missing = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        entryPoint.commence(missing, new MockHttpServletResponse(), new BadCredentialsException("no token"));

        String rawAuth = "Bearer top-secret-raw-token-value";
        MockHttpServletRequest failed = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        failed.addHeader("Authorization", rawAuth);
        entryPoint.commence(failed, new MockHttpServletResponse(), new BadCredentialsException("invalid"));

        MockHttpServletRequest forbidden = new MockHttpServletRequest(HttpMethod.POST.name(), "/mcp");
        forbidden.addHeader("Authorization", rawAuth);
        BearerTokenError scopeError = new BearerTokenError("insufficient_scope", HttpStatus.FORBIDDEN, "scope required", null);
        MockHttpServletResponse forbiddenResponse = new MockHttpServletResponse();
        entryPoint.commence(forbidden, forbiddenResponse, new OAuth2AuthenticationException(scopeError));
        assertThat(forbiddenResponse.getStatus()).isEqualTo(403);

        List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("status=401").contains("reason=missing_bearer_token"));
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("status=401").contains("reason=authentication_failed"));
        assertThat(messages).anySatisfy(msg -> assertThat(msg).contains("status=403").contains("reason=insufficient_scope"));
        assertThat(messages).noneMatch(msg -> msg.contains("top-secret-raw-token-value"));
    }

    @Test
    @DisplayName("OAuthTokenController logs rejected token requests without secrets or tokens")
    void tokenControllerLogsRejectionWithoutSecrets() {
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        OAuthTokenService oauthTokens = mock(OAuthTokenService.class);
        when(policy.tokenPolicy()).thenReturn(new TokenPolicy("https://issuer.example", "https://issuer.example/mcp",
                Duration.ofMinutes(15), Duration.ofDays(30)));
        when(oauthTokens.exchange(any())).thenReturn(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));

        OAuthTokenController controller = new OAuthTokenController(policy, oauthTokens);
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "refresh_token");
        form.add("refresh_token", "secret-refresh-token-value-12345");
        form.add("client_secret", "secret-client-credential-67890");

        assertThatThrownBy(() -> controller.token(form, null))
                .isInstanceOf(OAuthProtocolException.class);

        List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(messages).anySatisfy(msg -> assertThat(msg)
                .contains("grant_type=refresh_token")
                .contains("error=invalid_grant"));
        assertThat(messages).noneMatch(msg -> msg.contains("secret-refresh-token-value-12345")
                || msg.contains("secret-client-credential-67890"));
    }

    @Test
    @DisplayName("BoundedStreamableServerTransportProvider logs 404 session rejection without raw session ID")
    void transportLogsSessionNotFoundWithoutSessionId() throws Exception {
        JsonMapper rawMapper = JsonMapper.builder().build();
        McpServerStreamableHttpProperties streamable = new McpServerStreamableHttpProperties();
        streamable.setMcpEndpoint("/mcp");
        LedgerMcpProperties mcpProps = TestMcpProperties.of("test-token-0123456789", List.of("127.0.0.1"),
                List.of(), DataSize.ofMegabytes(1), Duration.ofSeconds(5), Duration.ofSeconds(30), 2L, Duration.ZERO);
        BoundedStreamableServerTransportProvider transport = new BoundedStreamableServerTransportProvider(
                rawMapper, streamable, mcpProps, Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC),
                mock(OAuthTokenService.class), mock(OAuthEndpointPolicy.class));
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

            List<String> messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                    .contains("method=POST").contains("status=404").contains("reason=session_not_found"));
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                    .contains("method=GET").contains("status=404").contains("reason=session_not_found"));
            assertThat(messages).anySatisfy(msg -> assertThat(msg)
                    .contains("method=DELETE").contains("status=404").contains("reason=session_not_found"));
            assertThat(messages).noneMatch(msg -> msg.contains(rawSessionId));
        } finally {
            transport.closeGracefully().block();
        }
    }
}
