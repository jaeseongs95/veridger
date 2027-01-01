// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.Filter;
import jakarta.servlet.ServletInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.core.env.MapPropertySource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.DelegatingServletInputStream;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.ClientOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.security.McpHttpExceptionAdvice;
import org.veridger.mcp.security.NoStoredCsrfTokens;
import org.veridger.mcp.security.PublicRequestSizeFilter;
import org.veridger.mcp.security.TransportOriginAuthorization;
import org.veridger.mcp.support.TestMcpProperties;
import tools.jackson.databind.json.JsonMapper;

/**
 * The OAuth security chain of the server as it is configured, over a policy and a token service of the test, asked over
 * HTTP with MockMvc.
 */
final class OAuthEndpoints implements AutoCloseable {

    @EnableWebMvc
    @EnableWebSecurity
    private static final class Web {
    }

    private final GenericWebApplicationContext context = new GenericWebApplicationContext();
    private final MockMvc mvc;

    private OAuthEndpoints(OAuthEndpointPolicy policy, OAuthTokenService tokens, OAuthAdminService admin,
            boolean registration) {
        LedgerMcpProperties properties = TestMcpProperties.bound(Map.of("oauth.enabled", "true",
                "oauth.dcr-enabled", Boolean.toString(registration)));
        context.setServletContext(new MockServletContext());
        context.getEnvironment().getPropertySources()
                .addFirst(new MapPropertySource("oauth", Map.of("ledger.mcp.oauth.enabled", "true")));
        new AnnotatedBeanDefinitionReader(context).register(Web.class, OAuthEndpointsSecurityConfiguration.class);
        context.registerBean(LedgerMcpProperties.class, () -> properties);
        context.registerBean(TransportOriginAuthorization.class, () -> new TransportOriginAuthorization(properties));
        context.registerBean(NoStoredCsrfTokens.class);
        context.registerBean(OAuthEndpointPolicy.class, () -> policy);
        context.registerBean(OAuthTokenService.class, () -> tokens);
        context.registerBean(OAuthAdminService.class, () -> admin);
        context.registerBean(OAuthKeyBootstrapService.class, () -> mock(OAuthKeyBootstrapService.class));
        context.registerBean(OAuthKeyStore.class, () -> mock(OAuthKeyStore.class));
        context.registerBean(JsonMapper.class, () -> JsonMapper.builder().build());
        context.registerBean(McpHttpExceptionAdvice.class,
                () -> new McpHttpExceptionAdvice(mock(MessageSourceAccessor.class), () -> new UUID(0, 1)));
        context.registerBean(PublicRequestSizeFilter.class, () -> new PublicRequestSizeFilter(properties,
                context.getBean("handlerExceptionResolver", HandlerExceptionResolver.class)));
        context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    /** The endpoints of a server whose OAuth is on unless the policy of the test says otherwise. */
    static OAuthEndpoints of(OAuthEndpointPolicy policy, OAuthTokenService tokens) {
        return new OAuthEndpoints(policy, tokens, mock(OAuthAdminService.class), false);
    }

    /** The endpoints with the registration endpoint as the setting {@code ledger.mcp.oauth.dcr-enabled} says. */
    static OAuthEndpoints registering(OAuthEndpointPolicy policy, OAuthAdminService admin, boolean turnedOn) {
        return new OAuthEndpoints(policy, mock(OAuthTokenService.class), admin, turnedOn);
    }

    /** {@code POST /oauth/register} with the JSON, or without a body. */
    MockHttpServletResponse register(@Nullable String body) throws Exception {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post("/oauth/register")
                .contentType(MediaType.APPLICATION_JSON);
        return perform(body == null ? request : request.content(body));
    }

    /** {@code POST /oauth/register} with a body of a declared length whose reading fails. */
    MockHttpServletResponse registerLosing(IOException failure) throws Exception {
        return mvc.perform(servlet -> {
            MockHttpServletRequest request = new MockHttpServletRequest(servlet, "POST", "/oauth/register") {
                @Override
                public long getContentLengthLong() {
                    return 10;
                }

                @Override
                public ServletInputStream getInputStream() {
                    return new DelegatingServletInputStream(new InputStream() {
                        @Override
                        public int read() throws IOException {
                            throw failure;
                        }
                    });
                }
            };
            request.setContentType(MediaType.APPLICATION_JSON_VALUE);
            return request;
        }).andReturn().getResponse();
    }

    /** A policy of a server at {@code https://mcp.example.test}. */
    static OAuthEndpointPolicy policy() {
        OAuthEndpointPolicy policy = mock(OAuthEndpointPolicy.class);
        when(policy.issuer()).thenReturn("https://mcp.example.test");
        when(policy.tokenPolicy()).thenReturn(TokenPolicy.of("https://mcp.example.test",
                "https://mcp.example.test/mcp", Duration.ofMinutes(15), Duration.ofDays(30)));
        return policy;
    }

    /** A token service that knows every client, so a request reaches the grant or the revocation. */
    static OAuthTokenService knowingEveryClient() {
        OAuthTokenService tokens = mock(OAuthTokenService.class);
        when(tokens.authenticate(any())).thenReturn(new ClientOutcome.Accepted("oc_x"));
        return tokens;
    }

    /** {@code POST path} with the form, and the {@code Authorization} header if one is given. */
    MockHttpServletResponse post(String path, Map<String, String> form, @Nullable String authorization)
            throws Exception {
        return perform(form(path, form, authorization));
    }

    static MockHttpServletRequestBuilder form(String path, Map<String, String> form, @Nullable String authorization) {
        MockHttpServletRequestBuilder request = MockMvcRequestBuilders.post(path)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .content(form.entrySet().stream()
                        .map(field -> field.getKey() + "="
                                + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8))
                        .collect(Collectors.joining("&")));
        return authorization == null ? request : request.header(HttpHeaders.AUTHORIZATION, authorization);
    }

    MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse();
    }

    @Override
    public void close() {
        context.close();
    }
}
