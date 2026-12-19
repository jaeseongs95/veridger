// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.mcp.support.TestMcpProperties;

/**
 * RequestSizeFilter enforces maxRequestSize on unknown-length bodies even without Transfer-Encoding (e.g. HTTP/2).
 */
class RequestSizeFilterUnknownLengthTest {

    @Test
    @DisplayName("unknown Content-Length without Transfer-Encoding exceeding maxBytes is refused with RequestTooLargeException")
    void unknownLengthWithoutTransferEncodingRefused() throws Exception {
        LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(),
                DataSize.ofBytes(16), Duration.ofSeconds(5));
        AtomicReference<Exception> resolved = new AtomicReference<>();
        HandlerExceptionResolver resolver = (req, res, handler, ex) -> {
            resolved.set(ex);
            res.setStatus(413);
            return null;
        };
        AttachmentUploadPolicy policy = mock(AttachmentUploadPolicy.class);
        when(policy.manifestLimitKiB()).thenReturn(10_240);
        RequestSizeFilter filter = new RequestSizeFilter(props, resolver, providerOf(policy));

        MockHttpServletRequest oversized = unknownLengthRequest(new byte[32]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();
        FilterChain chain = (req, res) -> chainCalled.set(true);

        filter.doFilter(oversized, response, chain);

        assertThat(chainCalled.get()).isFalse();
        assertThat(resolved.get()).isInstanceOf(RequestTooLargeException.class);
        assertThat(response.getStatus()).isEqualTo(413);
    }

    @Test
    @DisplayName("RequestSizeFilter scales default 1 MiB ceiling when attachment manifest limit exceeds 1024 KiB")
    void scalesDefaultLimitForLargeManifestPolicy() throws Exception {
        LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(),
                DataSize.ofMegabytes(1), Duration.ofSeconds(5));
        AtomicReference<Exception> resolved = new AtomicReference<>();
        HandlerExceptionResolver resolver = (req, res, handler, ex) -> {
            resolved.set(ex);
            res.setStatus(413);
            return null;
        };
        AttachmentUploadPolicy policy = mock(AttachmentUploadPolicy.class);
        when(policy.manifestLimitKiB()).thenReturn(10_240);
        RequestSizeFilter filter = new RequestSizeFilter(props, resolver, providerOf(policy));

        int twoMiB = 2 * 1024 * 1024;
        AtomicBoolean passed = new AtomicBoolean();
        filter.doFilter(unknownLengthRequest(new byte[twoMiB]), new MockHttpServletResponse(),
                (req, res) -> passed.set(true));
        assertThat(passed.get()).isTrue();
        assertThat(resolved.get()).isNull();

        MockHttpServletRequest declaredPass = new MockHttpServletRequest("POST", "/mcp");
        declaredPass.setContent(new byte[twoMiB]);
        passed.set(false);
        filter.doFilter(declaredPass, new MockHttpServletResponse(), (req, res) -> passed.set(true));
        assertThat(passed.get()).isTrue();

        int overExpanded = (10_240 + 65) * 1024;
        MockHttpServletRequest tooLarge = unknownLengthRequest(new byte[overExpanded]);
        MockHttpServletResponse resTooLarge = new MockHttpServletResponse();
        passed.set(false);
        filter.doFilter(tooLarge, resTooLarge, (req, res) -> passed.set(true));
        assertThat(passed.get()).isFalse();
        assertThat(resTooLarge.getStatus()).isEqualTo(413);
        assertThat(resolved.get()).isInstanceOf(RequestTooLargeException.class);
    }

    @Test
    @DisplayName("BufferedBodyRequest exposes buffered application/x-www-form-urlencoded parameters and content length after unknown-length buffering")
    void bufferedFormRequestExposesParametersAndContentLength() throws Exception {
        LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(),
                DataSize.ofKilobytes(4), Duration.ofSeconds(5));
        RequestSizeFilter filter = new RequestSizeFilter(props, (req, res, handler, ex) -> null,
                new StaticListableBeanFactory().getBeanProvider(AttachmentUploadPolicy.class));

        byte[] formBytes = "grant_type=authorization_code&scope=mcp%3Atools+offline_access&flag&dup=a&dup=b&"
                .getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest formReq = unknownLengthRequest(formBytes);
        formReq.setContentType("application/x-www-form-urlencoded; charset=UTF-8");
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();
        filter.doFilter(formReq, new MockHttpServletResponse(), (req, res) -> seen.set((HttpServletRequest) req));

        HttpServletRequest wrapped = seen.get();
        assertThat(wrapped).isNotNull();
        assertThat(wrapped.getContentLength()).isEqualTo(formBytes.length);
        assertThat(wrapped.getContentLengthLong()).isEqualTo(formBytes.length);
        assertThat(wrapped.getParameter("grant_type")).isEqualTo("authorization_code");
        assertThat(wrapped.getParameter("scope")).isEqualTo("mcp:tools offline_access");
        assertThat(wrapped.getParameter("flag")).isEmpty();
        assertThat(wrapped.getParameterValues("dup")).containsExactly("a", "b");
        assertThat(wrapped.getParameter("missing")).isNull();
        assertThat(wrapped.getParameterValues("missing")).isNull();
        assertThat(Collections.list(wrapped.getParameterNames()))
                .containsExactly("grant_type", "scope", "flag", "dup");
        Map<String, String[]> map = wrapped.getParameterMap();
        assertThat(map).containsKeys("grant_type", "scope", "flag", "dup");

        MockHttpServletRequest jsonReq = unknownLengthRequest("{\"k\":\"v\"}".getBytes(StandardCharsets.UTF_8));
        jsonReq.setContentType("application/json");
        jsonReq.addParameter("q", "1");
        AtomicReference<HttpServletRequest> seenJson = new AtomicReference<>();
        filter.doFilter(jsonReq, new MockHttpServletResponse(), (req, res) -> seenJson.set((HttpServletRequest) req));
        assertThat(seenJson.get().getParameter("q")).isEqualTo("1");
        assertThat(seenJson.get().getParameter("k")).isNull();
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

    private static ObjectProvider<AttachmentUploadPolicy> providerOf(AttachmentUploadPolicy policy) {
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        factory.addBean("attachmentUploadPolicy", policy);
        return factory.getBeanProvider(AttachmentUploadPolicy.class);
    }
}
