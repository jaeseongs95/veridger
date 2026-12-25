// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * The shared request body limit of both servers: the limit of a declared and of an undeclared length, the replay of a body read
 * from memory, the parameters of a form sent without a length, its one rule for a malformed form and its one charset, and the
 * range of the limit.
 */
@VeridgerKind("UNIT")
class BoundedBodyFilterTest {

    private static final String FORM = "application/x-www-form-urlencoded";

    /** The refusal of the test filter, so that a test tells a 413 from the other refusals. */
    static final class TooLarge extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;
    }

    /** A filter with a configured limit and the limit it uses for a request (a server may raise it). */
    static final class Limited extends BoundedBodyFilter {

        private final long raised;

        Limited(long maxBytes, long raised, HandlerExceptionResolver errors) {
            super(maxBytes, errors);
            this.raised = raised;
        }

        @Override
        protected long limit(HttpServletRequest request) {
            return raised;
        }

        @Override
        protected Exception tooLarge() {
            return new TooLarge();
        }
    }

    private final AtomicReference<@Nullable Exception> resolved = new AtomicReference<>();
    private final AtomicReference<@Nullable HttpServletRequest> passed = new AtomicReference<>();
    private final HandlerExceptionResolver resolver = (_, _, _, failure) -> {
        resolved.set(failure);
        return null;
    };
    private final FilterChain chain = (request, _) -> passed.set((HttpServletRequest) request);

    private Limited filter(long maxBytes) {
        return new Limited(maxBytes, maxBytes, resolver);
    }

    /** A request whose body declares no length, as one sent in chunks or over HTTP/2 without {@code Content-Length}. */
    private static MockHttpServletRequest unknownLength(@Nullable String contentType, byte[] body) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/endpoint") {
            @Override
            public long getContentLengthLong() {
                return -1L;
            }
        };
        if (contentType != null) {
            request.setContentType(contentType);
        }
        request.setContent(body);
        return request;
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private HttpServletRequest passedRequest() {
        HttpServletRequest request = passed.get();
        assertThat(request).as("the chain was called").isNotNull();
        return request;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7336")
    @Test
    @DisplayName("the parameters of a form sent without a length are the query parameters followed by the pairs of the body, decoded, "
            + "with the length of the body")
    void aChunkedFormHasItsParameters() throws Exception {
        byte[] body = ascii("a=hello+world&flag&&scope=mcp%3Atools+offline_access&a=second&q=2&");
        MockHttpServletRequest request = unknownLength(FORM + "; charset=UTF-8", body);
        request.addParameter("q", "1");

        filter(256).doFilter(request, new MockHttpServletResponse(), chain);

        HttpServletRequest wrapped = passedRequest();
        assertThat(resolved.get()).isNull();
        assertThat(wrapped.getParameter("a")).isEqualTo("hello world");
        assertThat(wrapped.getParameterValues("a")).containsExactly("hello world", "second");
        assertThat(wrapped.getParameter("flag")).isEmpty();
        assertThat(wrapped.getParameter("scope")).isEqualTo("mcp:tools offline_access");
        assertThat(wrapped.getParameterValues("q")).as("the query first, then the body").containsExactly("1", "2");
        assertThat(wrapped.getParameter("absent")).isNull();
        assertThat(wrapped.getParameterValues("absent")).isNull();
        assertThat(Collections.list(wrapped.getParameterNames())).containsExactly("q", "a", "flag", "scope");
        assertThat(wrapped.getParameterMap()).containsOnlyKeys("q", "a", "flag", "scope");
        assertThat(wrapped.getContentLength()).isEqualTo(body.length);
        assertThat(wrapped.getContentLengthLong()).isEqualTo(body.length);

        String[] values = wrapped.getParameterValues("a");
        values[0] = "changed";
        assertThat(wrapped.getParameter("a")).as("a caller cannot change the parameters").isEqualTo("hello world");

        String[] mapped = wrapped.getParameterMap().get("a");
        mapped[0] = "changed";
        assertThat(wrapped.getParameter("a")).as("nor through a value of the map").isEqualTo("hello world");
        assertThat(wrapped.getParameterMap().get("a")).containsExactly("hello world", "second");
        assertThat(wrapped.getParameterValues("a")).containsExactly("hello world", "second");
        assertThatThrownBy(() -> wrapped.getParameterMap().put("x", new String[] {"y"}))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7337")
    @Test
    @DisplayName("a form without a length may hold as many parameters as the container takes, counted with the query and "
            + "without empty pairs; one more is refused as a whole with 400 before the chain")
    void aChunkedFormHoldsAtMostTheParametersOfTheContainer() throws Exception {
        Limited filter = filter(16_384);
        String atLimit = "a=1&".repeat(BoundedBodyFilter.MAX_PARAMETERS) + "&&";

        filter.doFilter(unknownLength(FORM, ascii(atLimit)), new MockHttpServletResponse(), chain);
        assertThat(resolved.get()).isNull();
        assertThat(passedRequest().getParameterValues("a")).hasSize(BoundedBodyFilter.MAX_PARAMETERS);

        passed.set(null);
        filter.doFilter(unknownLength(FORM, ascii(atLimit + "b=2")), new MockHttpServletResponse(), chain);
        assertThat(passed.get()).as("one pair more").isNull();
        assertThat(resolved.get()).isInstanceOfSatisfying(ErrorResponseException.class,
                refused -> assertThat(refused.getStatusCode().value()).isEqualTo(400));

        resolved.set(null);
        MockHttpServletRequest withQuery = unknownLength(FORM, ascii(atLimit));
        withQuery.addParameter("q", "1");
        filter.doFilter(withQuery, new MockHttpServletResponse(), chain);
        assertThat(passed.get()).as("a parameter of the query and all of the body").isNull();
        assertThat(resolved.get()).isInstanceOf(ErrorResponseException.class);

        resolved.set(null);
        MockHttpServletRequest belowWithQuery = unknownLength(FORM,
                ascii("a=1&".repeat(BoundedBodyFilter.MAX_PARAMETERS - 2)));
        belowWithQuery.addParameter("q", "1", "2");
        filter.doFilter(belowWithQuery, new MockHttpServletResponse(), chain);
        assertThat(resolved.get()).isNull();
        assertThat(passedRequest().getParameterValues("q")).containsExactly("1", "2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7338")
    @Test
    @DisplayName("a JSON body sent without a length is replayed from memory as a stream and as text, as often as it is read, and is "
            + "not read as parameters")
    void aChunkedJsonBodyIsReplayed() throws Exception {
        byte[] body = "{\"k\":\"v\"}".getBytes(StandardCharsets.UTF_8);
        MockHttpServletRequest request = unknownLength("application/json", body);
        request.addParameter("q", "1");

        filter(64).doFilter(request, new MockHttpServletResponse(), chain);

        HttpServletRequest wrapped = passedRequest();
        assertThat(wrapped).isNotSameAs(request);
        assertThat(wrapped.getInputStream().readAllBytes()).isEqualTo(body);
        assertThat(wrapped.getInputStream().readAllBytes()).as("read a second time").isEqualTo(body);
        assertThat(wrapped.getReader().readLine()).isEqualTo("{\"k\":\"v\"}");
        assertThat(wrapped.getParameterMap()).containsOnlyKeys("q");
        assertThat(wrapped.getParameter("k")).isNull();
        assertThat(wrapped.getContentLength()).isEqualTo(body.length);

        ServletInputStream stream = wrapped.getInputStream();
        assertThat(stream.isReady()).isTrue();
        assertThat(stream.isFinished()).isFalse();
        assertThat(stream.read()).isEqualTo('{');
        byte[] rest = new byte[body.length];
        assertThat(stream.read(rest, 0, rest.length)).isEqualTo(body.length - 1);
        assertThat(stream.isFinished()).isTrue();
        assertThatThrownBy(() -> stream.setReadListener(null)).isInstanceOf(IllegalStateException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7339")
    @Test
    @DisplayName("a body without a length of exactly the limit is handed on whole; one byte more is refused before the chain")
    void anUndeclaredBodyAtTheLimitPassesAndOneByteMoreIsRefused() throws Exception {
        Limited filter = filter(16);

        filter.doFilter(unknownLength("application/json", new byte[16]), new MockHttpServletResponse(), chain);
        assertThat(passedRequest().getInputStream().readAllBytes()).hasSize(16);
        assertThat(resolved.get()).isNull();

        passed.set(null);
        filter.doFilter(unknownLength("application/json", new byte[17]), new MockHttpServletResponse(), chain);
        assertThat(passed.get()).isNull();
        assertThat(resolved.get()).isInstanceOf(TooLarge.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7340")
    @Test
    @DisplayName("a body that declares exactly the limit is handed on untouched; a declared length of one byte more is refused "
            + "without reading the body")
    void aDeclaredBodyAtTheLimitPassesAndOneByteMoreIsRefused() throws Exception {
        Limited filter = filter(16);
        MockHttpServletRequest atLimit = new MockHttpServletRequest("POST", "/endpoint");
        atLimit.setContent(new byte[16]);

        filter.doFilter(atLimit, new MockHttpServletResponse(), chain);
        assertThat(passedRequest()).isSameAs(atLimit);

        passed.set(null);
        MockHttpServletRequest over = new MockHttpServletRequest("POST", "/endpoint");
        over.setContent(new byte[17]);
        filter.doFilter(over, new MockHttpServletResponse(), chain);
        assertThat(passed.get()).isNull();
        assertThat(resolved.get()).isInstanceOf(TooLarge.class);
        assertThat(over.getInputStream().readAllBytes()).as("the body was not read").hasSize(17);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7341")
    @Test
    @DisplayName("an empty body without a length hands on the request of the container itself")
    void anEmptyUndeclaredBodyPassesTheRequestItself() throws Exception {
        MockHttpServletRequest empty = unknownLength(FORM, new byte[0]);

        filter(16).doFilter(empty, new MockHttpServletResponse(), chain);

        assertThat(passedRequest()).isSameAs(empty);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7342")
    @ParameterizedTest
    @ValueSource(strings = {"a=%ZZ", "a=%4", "a=%", "%G1=x", "=x", "ok=1&=", "a=%FF"})
    @DisplayName("a form without a length that has a broken escape, an empty name with a value or bytes that are not UTF-8 text is "
            + "refused as a whole with 400, as the container refuses the same body sent with a length")
    void aMalformedChunkedFormIsRefusedWith400(String form) throws Exception {
        filter(64).doFilter(unknownLength(FORM + ";charset=UTF-8", ascii(form)), new MockHttpServletResponse(), chain);

        assertThat(passed.get()).isNull();
        assertThat(resolved.get()).isInstanceOfSatisfying(ErrorResponseException.class,
                refused -> assertThat(refused.getStatusCode().value()).isEqualTo(400));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7343")
    @Test
    @DisplayName("a body with a broken escape that is not a form is handed on as it is: only a form body is decoded")
    void aMalformedEscapeOutsideAFormPasses() throws Exception {
        filter(64).doFilter(unknownLength("text/plain", ascii("a=%ZZ")), new MockHttpServletResponse(), chain);

        assertThat(resolved.get()).isNull();
        assertThat(passedRequest().getReader().readLine()).isEqualTo("a=%ZZ");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7446")
    @Test
    @DisplayName("the escapes of a form are decoded with the charset of the request, and with UTF-8 when the request names none")
    void theFormIsDecodedWithTheCharsetOfTheRequest() throws Exception {
        filter(64).doFilter(unknownLength(FORM + "; charset=ISO-8859-1", ascii("name=caf%E9")), new MockHttpServletResponse(),
                chain);
        assertThat(passedRequest().getParameter("name")).isEqualTo("café");

        passed.set(null);
        filter(64).doFilter(unknownLength(FORM, ascii("name=caf%C3%A9")), new MockHttpServletResponse(), chain);
        assertThat(passedRequest().getParameter("name")).isEqualTo("café");

        passed.set(null);
        MockHttpServletRequest encoded = unknownLength(FORM, ascii("name=caf%E9"));
        encoded.setCharacterEncoding("ISO-8859-1");
        filter(64).doFilter(encoded, new MockHttpServletResponse(), chain);
        assertThat(passedRequest().getParameter("name")).as("the character encoding of the request").isEqualTo("café");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7447")
    @Test
    @DisplayName("the text of a body without a length is read with the charset of the request")
    void theTextIsReadWithTheCharsetOfTheRequest() throws Exception {
        byte[] body = "café".getBytes(StandardCharsets.ISO_8859_1);

        filter(64).doFilter(unknownLength("text/plain; charset=ISO-8859-1", body), new MockHttpServletResponse(), chain);

        assertThat(passedRequest().getReader().readLine()).isEqualTo("café");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7448")
    @ParameterizedTest
    @ValueSource(strings = {"not a media type", "application/json; charset=bad!name", "application/json; charset=X-UNKNOWN-999"})
    @DisplayName("a Content-Type or a charset that cannot be read is refused with 415 before the chain")
    void anUnreadableContentTypeIsRefusedWith415(String contentType) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/endpoint");
        request.addHeader("Content-Type", contentType);

        filter(64).doFilter(request, new MockHttpServletResponse(), chain);

        assertThat(passed.get()).isNull();
        assertThat(resolved.get()).isInstanceOf(HttpMediaTypeNotSupportedException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7449")
    @Test
    @DisplayName("the refusal of a Content-Type that is no media type says so, and the one of a charset that cannot be read "
            + "names the charset")
    void aRefusedContentTypeSaysWhatCouldNotBeRead() throws Exception {
        MockHttpServletRequest noMediaType = new MockHttpServletRequest("POST", "/endpoint");
        noMediaType.addHeader("Content-Type", "not a media type");
        filter(64).doFilter(noMediaType, new MockHttpServletResponse(), chain);
        assertThat(resolved.get()).isInstanceOf(HttpMediaTypeNotSupportedException.class)
                .hasMessageStartingWith("Invalid Content-Type: ").hasMessageNotContaining("character encoding");

        resolved.set(null);
        // a character encoding that the application set, which the container decodes the body with
        MockHttpServletRequest unknownCharset = new MockHttpServletRequest("POST", "/endpoint") {
            @Override
            public String getCharacterEncoding() {
                return "X-UNKNOWN-999";
            }
        };
        unknownCharset.addHeader("Content-Type", "application/json");
        filter(64).doFilter(unknownCharset, new MockHttpServletResponse(), chain);
        assertThat(resolved.get()).isInstanceOf(HttpMediaTypeNotSupportedException.class)
                .hasMessageStartingWith("Unsupported character encoding: ").hasMessageContaining("X-UNKNOWN-999");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7450")
    @Test
    @DisplayName("a server may raise the limit of a request: the raised limit holds for a declared and an undeclared length")
    void aRaisedLimitHolds() throws Exception {
        Limited filter = new Limited(8, 16, resolver);

        filter.doFilter(unknownLength("application/json", new byte[16]), new MockHttpServletResponse(), chain);
        assertThat(passedRequest().getContentLength()).isEqualTo(16);

        passed.set(null);
        MockHttpServletRequest declared = new MockHttpServletRequest("POST", "/endpoint");
        declared.setContent(new byte[12]);
        filter.doFilter(declared, new MockHttpServletResponse(), chain);
        assertThat(passedRequest()).isSameAs(declared);

        passed.set(null);
        filter.doFilter(unknownLength("application/json", new byte[17]), new MockHttpServletResponse(), chain);
        assertThat(passed.get()).isNull();
        assertThat(resolved.get()).isInstanceOf(TooLarge.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7451")
    @ParameterizedTest
    @ValueSource(longs = {4L, RequestBodyLimit.MAX_BYTES + 1})
    @DisplayName("a limit of a request below the configured one or above the largest one is a fault of the server, not a request")
    void aRaisedLimitOutOfRangeIsAFault(long raised) {
        Limited filter = new Limited(8, raised, resolver);

        assertThatThrownBy(() -> filter.doFilter(unknownLength("application/json", new byte[1]), new MockHttpServletResponse(),
                chain)).isInstanceOf(IllegalStateException.class);
        assertThat(passed.get()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7452")
    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, -1L, 0L, RequestBodyLimit.MAX_BYTES + 1, 2L * 1024 * 1024 * 1024, 3L * 1024 * 1024 * 1024,
            Long.MAX_VALUE})
    @DisplayName("a configured limit outside 1B to 2147483646B, 2 GiB and more included, is refused when the filter is made, so it "
            + "never fails a request")
    void aLimitOutOfRangeIsRefusedWhenTheFilterIsMade(long maxBytes) {
        assertThat(RequestBodyLimit.isUsable(maxBytes)).isFalse();
        assertThatThrownBy(() -> new Limited(maxBytes, maxBytes, resolver)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(Long.toString(maxBytes));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7453")
    @Test
    @DisplayName("the smallest and the largest limit are accepted")
    void theBoundsOfTheLimitAreAccepted() {
        assertThat(RequestBodyLimit.isUsable(RequestBodyLimit.MIN_BYTES)).isTrue();
        assertThat(RequestBodyLimit.isUsable(RequestBodyLimit.MAX_BYTES)).isTrue();
        assertThat(RequestBodyLimit.MAX_BYTES).isEqualTo(Integer.MAX_VALUE - 1L);
        assertThat(new Limited(RequestBodyLimit.MIN_BYTES, RequestBodyLimit.MIN_BYTES, resolver).maxBytes()).isEqualTo(1L);
        assertThat(new Limited(RequestBodyLimit.MAX_BYTES, RequestBodyLimit.MAX_BYTES, resolver).maxBytes())
                .isEqualTo(RequestBodyLimit.MAX_BYTES);
    }
}
