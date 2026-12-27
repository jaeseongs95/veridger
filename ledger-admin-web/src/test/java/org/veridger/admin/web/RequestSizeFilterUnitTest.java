// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.util.unit.DataSize;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.SignInMethod;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;
import org.veridger.domain.model.ReviewGuidelines;
import org.veridger.web.RequestBodyLimit;

/**
 * The admin web's request size filter: its refusal ({@link AdminCode#PAYLOAD_TOO_LARGE}), the parameters of a chunked form that
 * the security chain reads, and the range of its limit. The reading, the replay and the form rules themselves are tested once, in
 * {@code BoundedBodyFilterTest} of ledger-web.
 */
@VeridgerKind("UNIT")
class RequestSizeFilterUnitTest {

    /** The filter with the limit {@code maxBytes}, whose refusals go to {@code resolved}. */
    static RequestSizeFilter filter(long maxBytes, AtomicReference<@Nullable Exception> resolved) {
        LedgerAdminProperties props = new LedgerAdminProperties(
                "admin-token-0123456789", "agent-token-0123456789", List.of("127.0.0.1"),
                DataSize.ofBytes(maxBytes), Path.of("/tmp/d.yaml"), Path.of("/tmp/d"),
                new LedgerAdminProperties.Lockout(Duration.ofSeconds(60), 50, Duration.ofSeconds(1)),
                new LedgerAdminProperties.Oidc(null, null),
                new LedgerAdminProperties.Mcp(null, Duration.ofSeconds(2)),
                SignInMethod.TOKEN,
                new LedgerAdminProperties.Passkey(null, List.of(), "Ledger admin"),
                new LedgerAdminProperties.Update(true, "jaeseongs95/veridger", "https://api.github.com",
                        List.of("github.com"), Path.of("/tmp/u"), Duration.ofSeconds(10), "4.3.1", null));
        HandlerExceptionResolver resolver = (_, _, _, ex) -> {
            resolved.set(ex);
            return null;
        };
        return new RequestSizeFilter(props, resolver);
    }

    private static MockHttpServletRequest chunkedRequest(String contentType, byte[] bytes) {
        return new MockHttpServletRequest("POST", "/console") {
            {
                setContentType(contentType);
            }

            @Override
            public long getContentLengthLong() {
                return -1L;
            }

            @Override
            public ServletInputStream getInputStream() {
                ByteArrayInputStream bais = new ByteArrayInputStream(bytes);
                return new ServletInputStream() {
                    @Override
                    public int read() {
                        return bais.read();
                    }

                    @Override
                    public boolean isFinished() {
                        return bais.available() == 0;
                    }

                    @Override
                    public boolean isReady() {
                        return true;
                    }

                    @Override
                    public void setReadListener(ReadListener listener) {
                        // test stub
                    }
                };
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0134")
    @Test
    @DisplayName("ADM-RSF-01 RequestSizeFilter rejects oversized declared or chunked bodies with PAYLOAD_TOO_LARGE")
    void rejectsOversizedBodies() throws Exception {
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
        RequestSizeFilter filter = filter(16L, resolved);

        MockHttpServletRequest declaredTooBig = new MockHttpServletRequest("POST", "/console");
        declaredTooBig.setContent("01234567890123456789".getBytes(StandardCharsets.UTF_8));
        filter.doFilter(declaredTooBig, new MockHttpServletResponse(), (_, _) -> {
            throw new AssertionError("should not pass");
        });
        assertThat(resolved.get()).isInstanceOfSatisfying(AdminException.class,
                e -> assertThat(e.code()).isEqualTo(AdminCode.PAYLOAD_TOO_LARGE));

        resolved.set(null);
        MockHttpServletRequest chunkedTooBig = chunkedRequest("application/json",
                "01234567890123456789".getBytes(StandardCharsets.UTF_8));
        filter.doFilter(chunkedTooBig, new MockHttpServletResponse(), (_, _) -> {
            throw new AssertionError("should not pass");
        });
        assertThat(resolved.get()).isInstanceOfSatisfying(AdminException.class,
                e -> assertThat(e.code()).isEqualTo(AdminCode.PAYLOAD_TOO_LARGE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7489")
    @Test
    @DisplayName("ADM-RSF-02 RequestSizeFilter hands a chunked form on with the CSRF token among its parameters")
    void handsChunkedFormsOnWithTheirParameters() throws Exception {
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
        RequestSizeFilter filter = filter(256L, resolved);

        AtomicReference<@Nullable HttpServletRequest> seen = new AtomicReference<>();
        MockHttpServletRequest formReq = chunkedRequest("application/x-www-form-urlencoded;charset=UTF-8",
                "_csrf=token-value&name=hello+world".getBytes(StandardCharsets.UTF_8));
        filter.doFilter(formReq, new MockHttpServletResponse(), (req, _) -> seen.set((HttpServletRequest) req));
        HttpServletRequest wrapped = Objects.requireNonNull(seen.get());
        assertThat(wrapped.getParameter("_csrf")).isEqualTo("token-value");
        assertThat(wrapped.getParameter("name")).isEqualTo("hello world");
        assertThat(resolved.get()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7925")
    @Test
    @DisplayName("with the largest limit that can be configured, a route that takes a rule document keeps that limit and still answers")
    void theHigherLimitStaysWithinTheRange() throws Exception {
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
        AtomicReference<@Nullable HttpServletRequest> seen = new AtomicReference<>();
        MockHttpServletRequest importing = chunkedRequest("application/json", "{}".getBytes(StandardCharsets.UTF_8));
        importing.setRequestURI("/api/rule-sets/TEAM/imports");

        filter(RequestBodyLimit.MAX_BYTES, resolved).doFilter(importing, new MockHttpServletResponse(),
                (req, _) -> seen.set((HttpServletRequest) req));

        assertThat(seen.get()).isNotNull();
        assertThat(resolved.get()).isNull();

        // the limit of the route is asked for a length above the configured one
        MockHttpServletRequest declared = new MockHttpServletRequest("POST", "/api/rule-sets/TEAM/imports") {
            @Override
            public long getContentLengthLong() {
                return RequestBodyLimit.MAX_BYTES + 1;
            }
        };
        filter(RequestBodyLimit.MAX_BYTES, resolved).doFilter(declared, new MockHttpServletResponse(), (_, _) -> {
            throw new AssertionError("should not pass");
        });
        assertThat(resolved.get()).isInstanceOfSatisfying(AdminException.class,
                e -> assertThat(e.code()).isEqualTo(AdminCode.PAYLOAD_TOO_LARGE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-NEW-h2-1")
    @Test
    @DisplayName("the form of the review guidelines takes the longest text of the page URL encoded; other routes keep their limit")
    void theLongestGuidelinesFit() throws Exception {
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
        long configured = DataSize.ofKilobytes(64).toBytes();
        RequestSizeFilter filter = filter(configured, resolved);
        // a Korean character is nine bytes of a URL encoded form, after the name of the field and beside the CSRF token
        long longest = 9L * ReviewGuidelines.MAX_LENGTH + "_csrf=token&version=0&guidelines=".length();

        AtomicReference<@Nullable HttpServletRequest> seen = new AtomicReference<>();
        filter.doFilter(declared("/reviews/guidelines", longest), new MockHttpServletResponse(),
                (req, _) -> seen.set((HttpServletRequest) req));
        assertThat(resolved.get()).isNull();
        assertThat(seen.get()).isNotNull();

        for (MockHttpServletRequest refused : List.of(declared("/reviews/guidelines", longest + configured),
                declared("/reviews", configured + 1))) {
            resolved.set(null);
            filter.doFilter(refused, new MockHttpServletResponse(), (_, _) -> {
                throw new AssertionError("should not pass");
            });
            assertThat(resolved.get()).isInstanceOfSatisfying(AdminException.class,
                    e -> assertThat(e.code()).isEqualTo(AdminCode.PAYLOAD_TOO_LARGE));
        }
    }

    private static MockHttpServletRequest declared(String path, long length) {
        return new MockHttpServletRequest("POST", path) {
            @Override
            public long getContentLengthLong() {
                return length;
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7490")
    @Test
    @DisplayName("ADM-RSF-03 RequestSizeFilter refuses a limit of 2 GiB or more when it is made instead of failing a chunked request")
    void refusesALimitItCannotEnforce() {
        AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();

        assertThatThrownBy(() -> filter(2L * 1024 * 1024 * 1024, resolved)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> filter(Integer.MAX_VALUE, resolved)).isInstanceOf(IllegalArgumentException.class);
    }
}
