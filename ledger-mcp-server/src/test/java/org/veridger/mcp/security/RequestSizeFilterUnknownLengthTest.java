// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.springframework.ai.mcp.server.common.autoconfigure.properties.McpServerStreamableHttpProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.TestMcpProperties;
import org.veridger.web.BoundedBodyFilter;

/**
 * RequestSizeFilter enforces maxRequestSize on unknown-length bodies even without Transfer-Encoding (e.g. HTTP/2).
 */
@VeridgerKind("UNIT")
class RequestSizeFilterUnknownLengthTest {

    private final List<AnnotationConfigApplicationContext> opened = new ArrayList<>();

    @AfterEach
    void close() {
        opened.forEach(AnnotationConfigApplicationContext::close);
    }

    /** The filter as a container puts it together; without a policy the attachments are not configured. */
    private RequestSizeFilter filter(LedgerMcpProperties properties, HandlerExceptionResolver errors,
            @Nullable AttachmentUploadPolicy policy) {
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        opened.add(context);
        context.registerBean(LedgerMcpProperties.class, () -> properties);
        context.registerBean("handlerExceptionResolver", HandlerExceptionResolver.class, () -> errors);
        if (policy != null) {
            // a registration reads the condition of its class at once: the attachments are on before it
            context.getEnvironment().getPropertySources()
                    .addFirst(new MapPropertySource("test", Map.of("ledger.attachments.directory", "unused")));
            context.registerBean(AttachmentUploadPolicy.class, () -> policy);
        }
        context.register(RequestSizeFilter.class);
        context.refresh();
        return context.getBean(RequestSizeFilter.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6760")
    @Test
    @DisplayName("unknown Content-Length without Transfer-Encoding exceeding maxBytes is refused with RequestTooLargeException")
    void unknownLengthWithoutTransferEncodingRefused() throws Exception {
        LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(),
                DataSize.ofBytes(16), Duration.ofSeconds(5));
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
        HandlerExceptionResolver resolver = (_, res, _, ex) -> {
            resolved.set(ex);
            res.setStatus(413);
            return null;
        };
        AttachmentUploadPolicy policy = mock(AttachmentUploadPolicy.class);
        when(policy.manifestLimitKiB()).thenReturn(10_240);
        RequestSizeFilter filter = filter(props, resolver, policy);

        MockHttpServletRequest oversized = unknownLengthRequest(new byte[32]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();
        FilterChain chain = (_, _) -> chainCalled.set(true);

        filter.doFilter(oversized, response, chain);

        assertThat(chainCalled.get()).isFalse();
        assertThat(resolved.get()).isInstanceOf(RequestTooLargeException.class);
        assertThat(response.getStatus()).isEqualTo(413);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6761")
    @Test
    @DisplayName("RequestSizeFilter scales default 1 MiB ceiling when attachment manifest limit exceeds 1024 KiB")
    void scalesDefaultLimitForLargeManifestPolicy() throws Exception {
        LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(),
                DataSize.ofMegabytes(1), Duration.ofSeconds(5));
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
        HandlerExceptionResolver resolver = (_, res, _, ex) -> {
            resolved.set(ex);
            res.setStatus(413);
            return null;
        };
        AttachmentUploadPolicy policy = mock(AttachmentUploadPolicy.class);
        when(policy.manifestLimitKiB()).thenReturn(10_240);
        RequestSizeFilter filter = filter(props, resolver, policy);

        int twoMiB = 2 * 1024 * 1024;
        AtomicBoolean passed = new AtomicBoolean();
        filter.doFilter(unknownLengthRequest(new byte[twoMiB]), new MockHttpServletResponse(),
                (_, _) -> passed.set(true));
        assertThat(passed.get()).isTrue();
        assertThat(resolved.get()).isNull();

        MockHttpServletRequest declaredPass = new MockHttpServletRequest("POST", "/mcp");
        declaredPass.setContent(new byte[twoMiB]);
        passed.set(false);
        filter.doFilter(declaredPass, new MockHttpServletResponse(), (_, _) -> passed.set(true));
        assertThat(passed.get()).isTrue();

        int overExpanded = (10_240 + 65) * 1024;
        MockHttpServletRequest tooLarge = unknownLengthRequest(new byte[overExpanded]);
        MockHttpServletResponse resTooLarge = new MockHttpServletResponse();
        passed.set(false);
        filter.doFilter(tooLarge, resTooLarge, (_, _) -> passed.set(true));
        assertThat(passed.get()).isFalse();
        assertThat(resTooLarge.getStatus()).isEqualTo(413);
        assertThat(resolved.get()).isInstanceOf(RequestTooLargeException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6913")
    @Test
    @DisplayName("RequestSizeFilter refuses a limit of 2 GiB or more when it is made instead of failing a request without a length")
    void refusesALimitItCannotEnforce() {
        HandlerExceptionResolver resolver = (_, _, _, _) -> null;
        for (DataSize tooLarge : List.of(DataSize.ofGigabytes(2), DataSize.ofGigabytes(3), DataSize.ofBytes(Integer.MAX_VALUE))) {
            LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(), tooLarge,
                    Duration.ofSeconds(5));

            // the container reports the refusal of the constructor as the cause of its own failure
            assertThatThrownBy(() -> filter(props, resolver, null))
                    .as("%s", tooLarge).hasRootCauseInstanceOf(IllegalArgumentException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6914")
    @Test
    @DisplayName("a large manifest limit raises the body limit of the MCP endpoint only: OAuth and the CI API keep the configured one")
    void theOtherEndpointsKeepTheConfiguredLimit() throws Exception {
        LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(),
                DataSize.ofMegabytes(1), Duration.ofSeconds(5));
        HandlerExceptionResolver resolver = (_, res, _, ex) -> {
            res.setStatus(ex instanceof RequestTooLargeException ? 413 : 500);
            return null;
        };
        AttachmentUploadPolicy policy = mock(AttachmentUploadPolicy.class);
        when(policy.manifestLimitKiB()).thenReturn(10_240);
        McpWebConfiguration configuration = new McpWebConfiguration();
        FilterRegistrationBean<PublicRequestSizeFilter> open = configuration
                .publicRequestSizeFilterRegistration(new PublicRequestSizeFilter(props, resolver));
        FilterRegistrationBean<RequestSizeFilter> mcp = configuration.requestSizeFilterRegistration(
                filter(props, resolver, policy), new McpServerStreamableHttpProperties());

        assertThat(open.getUrlPatterns()).containsExactlyInAnyOrder("/oauth/*", "/api/ci/*");
        assertThat(mcp.getUrlPatterns()).containsExactly("/mcp");
        int oneMiB = 1024 * 1024;
        assertThat(statusOf(open, oneMiB)).isEqualTo(200);
        assertThat(statusOf(open, oneMiB + 1)).isEqualTo(413);
        assertThat(statusOf(mcp, oneMiB + 1)).isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8340")
    @Test
    @DisplayName("a request without a body, or with a body within the configured limit, does not look up the manifest limit")
    void theManifestLimitIsReadOnlyForABodyOverTheConfiguredLimit() throws Exception {
        LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(),
                DataSize.ofMegabytes(1), Duration.ofSeconds(5));
        AttachmentUploadPolicy policy = mock(AttachmentUploadPolicy.class);
        RequestSizeFilter filter = filter(props, (_, _, _, _) -> null, policy);
        AtomicInteger passed = new AtomicInteger();

        for (int bytes : new int[] {0, 1024 * 1024}) {
            filter.doFilter(unknownLengthRequest(new byte[bytes]), new MockHttpServletResponse(),
                    (_, _) -> passed.incrementAndGet());
        }

        assertThat(passed.get()).isEqualTo(2);
        verifyNoInteractions(policy);
    }

    /** The status of a request with that many bytes and no declared length: 200 when the filter hands it on. */
    private static int statusOf(FilterRegistrationBean<? extends BoundedBodyFilter> registration, int bytes) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean passed = new AtomicBoolean();
        Objects.requireNonNull(registration.getFilter()).doFilter(unknownLengthRequest(new byte[bytes]), response,
                (_, _) -> passed.set(true));
        assertThat(passed.get()).isEqualTo(response.getStatus() == 200);
        return response.getStatus();
    }

    private static MockHttpServletRequest unknownLengthRequest(byte[] body) {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/mcp") {
            @Override
            public long getContentLengthLong() {
                return -1L;
            }
        };
        req.setContent(body);
        return req;
    }
}
