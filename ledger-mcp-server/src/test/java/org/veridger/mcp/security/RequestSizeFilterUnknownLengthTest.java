// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.FilterChain;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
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
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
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
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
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
    @DisplayName("RequestSizeFilter refuses a limit of 2 GiB or more when it is made instead of failing a request without a length")
    void refusesALimitItCannotEnforce() {
        HandlerExceptionResolver resolver = (req, res, handler, ex) -> null;
        ObjectProvider<AttachmentUploadPolicy> noAttachments =
                new StaticListableBeanFactory().getBeanProvider(AttachmentUploadPolicy.class);
        for (DataSize tooLarge : List.of(DataSize.ofGigabytes(2), DataSize.ofGigabytes(3), DataSize.ofBytes(Integer.MAX_VALUE))) {
            LedgerMcpProperties props = TestMcpProperties.of("0123456789abcdef", List.of("127.0.0.1"), List.of(), tooLarge,
                    Duration.ofSeconds(5));

            assertThatThrownBy(() -> new RequestSizeFilter(props, resolver, noAttachments))
                    .as("%s", tooLarge).isInstanceOf(IllegalArgumentException.class);
        }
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
