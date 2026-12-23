// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import java.time.Duration;
import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Admin RequestSizeFilter enforces maxRequestSize on unknown-length bodies even without Transfer-Encoding.
 */
@VeridgerKind("UNIT")
class RequestSizeFilterUnknownLengthTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0223")
    @Test
    @DisplayName("admin filter refuses unknown Content-Length without Transfer-Encoding exceeding maxBytes with PAYLOAD_TOO_LARGE")
    void adminUnknownLengthWithoutTransferEncodingRefused() throws Exception {
        LedgerAdminProperties props = new LedgerAdminProperties("0123456789abcdef", "fedcba9876543210",
                List.of("127.0.0.1"), DataSize.ofBytes(16), Path.of("/etc/veridger/jdbc-driver.yaml"),
                Path.of("/etc/veridger/drivers"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null), new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)), null,
                new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"), new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com", List.of("github.com"),
                Path.of("update"), Duration.ofSeconds(10), "0.0.0", null));
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
        HandlerExceptionResolver resolver = (_, res, _, ex) -> {
            resolved.set(ex);
            res.setStatus(413);
            return null;
        };
        RequestSizeFilter filter = new RequestSizeFilter(props, resolver);

        MockHttpServletRequest oversized = new MockHttpServletRequest("POST", "/login") {
            @Override
            public long getContentLengthLong() {
                return -1L;
            }
        };
        oversized.setContent(new byte[32]);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();
        FilterChain chain = (_, _) -> chainCalled.set(true);

        filter.doFilter(oversized, response, chain);

        assertThat(chainCalled.get()).isFalse();
        assertThat(resolved.get()).isInstanceOfSatisfying(AdminException.class,
                e -> assertThat(e.code()).isEqualTo(AdminCode.PAYLOAD_TOO_LARGE));
        assertThat(response.getStatus()).isEqualTo(413);
    }
}
