// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.context.support.MessageSourceAccessor;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthenticationToken;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.util.unit.DataSize;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.mcp.support.TestMcpProperties;

/**
 * Unit tests covering boundary and error branches of {@link RequestSizeFilter}, {@link McpHttpExceptionAdvice},
 * {@link AgentTokenProvider}, and {@link TransportOriginAuthorization}.
 */
class McpSecurityBoundaryUnitTest {

    private static final String VALID_TOKEN = "0123456789abcdef";

    @Test
    @DisplayName("RequestSizeFilter rejects malformed Content-Type and unsupported charsets with HttpMediaTypeNotSupportedException")
    void requestSizeFilterRejectsBadContentTypeAndCharset() throws Exception {
        LedgerMcpProperties props = properties(DataSize.ofBytes(64));
        AtomicReference<Exception> resolved = new AtomicReference<>();
        HandlerExceptionResolver resolver = (req, res, handler, ex) -> {
            resolved.set(ex);
            res.setStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE.value());
            return null;
        };
        RequestSizeFilter filter = new RequestSizeFilter(props, resolver, noAttachments());

        for (String contentType : List.of("not-a-media-type", "application/json; charset=bad!name",
                "application/json; charset=X-UNSUPPORTED-CHARSET-999")) {
            resolved.set(null);
            AtomicBoolean chainCalled = new AtomicBoolean();
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/mcp");
            req.setContentType(contentType);
            MockHttpServletResponse res = new MockHttpServletResponse();

            filter.doFilter(req, res, (r, w) -> chainCalled.set(true));

            assertThat(chainCalled.get()).isFalse();
            assertThat(resolved.get()).isInstanceOf(HttpMediaTypeNotSupportedException.class);
        }
    }

    @Test
    @DisplayName("RequestSizeFilter buffers unknown-length bodies, supports stream and reader methods, and skips wrapping empty bodies")
    void requestSizeFilterBuffersUnknownLengthAndSkipsEmptyBody() throws Exception {
        LedgerMcpProperties props = properties(DataSize.ofBytes(64));
        RequestSizeFilter filter = new RequestSizeFilter(props, (req, res, h, ex) -> null, noAttachments());

        // Empty unknown-length body passes original request unwrapped
        MockHttpServletRequest emptyReq = unknownLengthRequest(new byte[0]);
        emptyReq.setContentType("   ");
        emptyReq.setCharacterEncoding("ISO-8859-1");
        AtomicReference<HttpServletRequest> seen = new AtomicReference<>();
        filter.doFilter(emptyReq, new MockHttpServletResponse(), (req, res) -> seen.set((HttpServletRequest) req));
        assertThat(seen.get()).isSameAs(emptyReq);

        // Non-empty unknown-length body with ISO-8859-1 Content-Type exercises BufferedBodyRequest stream & reader
        byte[] isoBytes = "caf\u00e9".getBytes(StandardCharsets.ISO_8859_1);
        MockHttpServletRequest bodyReq = unknownLengthRequest(isoBytes);
        bodyReq.setContentType("text/plain; charset=ISO-8859-1");
        AtomicReference<String> readerText = new AtomicReference<>();
        AtomicReference<byte[]> streamBytes = new AtomicReference<>();
        filter.doFilter(bodyReq, new MockHttpServletResponse(), (req, res) -> {
            HttpServletRequest wrapped = (HttpServletRequest) req;
            assertThat(wrapped).isNotSameAs(bodyReq);
            readerText.set(wrapped.getReader().readLine());

            ServletInputStream in = wrapped.getInputStream();
            assertThat(in.isReady()).isTrue();
            assertThat(in.isFinished()).isFalse();
            assertThatThrownBy(() -> in.setReadListener(mock(ReadListener.class)))
                    .isInstanceOf(IllegalStateException.class);
            int first = in.read();
            byte[] rest = new byte[isoBytes.length - 1];
            int count = in.read(rest, 0, rest.length);
            assertThat(count).isEqualTo(rest.length);
            assertThat(in.isFinished()).isTrue();
            byte[] all = new byte[isoBytes.length];
            all[0] = (byte) first;
            System.arraycopy(rest, 0, all, 1, rest.length);
            streamBytes.set(all);
        });
        assertThat(readerText.get()).isEqualTo("caf\u00e9");
        assertThat(streamBytes.get()).isEqualTo(isoBytes);
    }

    @Test
    @DisplayName("RequestSizeFilter enforces maxBytes when uploadPolicy is absent or manifestLimitKiB is at most 1024")
    void requestSizeFilterEffectiveLimitFallbackBranches() throws Exception {
        LedgerMcpProperties props = properties(DataSize.ofMegabytes(1));
        AtomicReference<Exception> resolved = new AtomicReference<>();
        HandlerExceptionResolver resolver = (req, res, h, ex) -> {
            resolved.set(ex);
            return null;
        };

        // Attachments not configured: no AttachmentUploadPolicy bean (getIfAvailable() == null)
        RequestSizeFilter withEmptyProvider = new RequestSizeFilter(props, resolver, noAttachments());
        MockHttpServletRequest overOneMiB = new MockHttpServletRequest("POST", "/mcp");
        overOneMiB.setContent(new byte[1024 * 1024 + 10]);
        withEmptyProvider.doFilter(overOneMiB, new MockHttpServletResponse(), (req, res) -> {
            throw new AssertionError("chain must not be called");
        });
        assertThat(resolved.get()).isInstanceOf(RequestTooLargeException.class);

        // Policy with manifestLimitKiB <= 1024 retains 1 MiB ceiling
        resolved.set(null);
        AttachmentUploadPolicy smallPolicy = mock(AttachmentUploadPolicy.class);
        when(smallPolicy.manifestLimitKiB()).thenReturn(1024);
        StaticListableBeanFactory factory = new StaticListableBeanFactory();
        factory.addBean("policy", smallPolicy);
        RequestSizeFilter withSmallPolicy = new RequestSizeFilter(props, resolver,
                factory.getBeanProvider(AttachmentUploadPolicy.class));
        withSmallPolicy.doFilter(overOneMiB, new MockHttpServletResponse(), (req, res) -> {
            throw new AssertionError("chain must not be called");
        });
        assertThat(resolved.get()).isInstanceOf(RequestTooLargeException.class);
    }

    @Test
    @DisplayName("RequestSizeFilter refuses a missing collaborator instead of running without it")
    void requestSizeFilterRefusesAMissingCollaborator() {
        LedgerMcpProperties props = properties(DataSize.ofMegabytes(1));
        HandlerExceptionResolver resolver = (req, res, h, ex) -> null;
        ObjectProvider<AttachmentUploadPolicy> uploadPolicy = noAttachments();

        assertThatThrownBy(() -> new RequestSizeFilter(null, resolver, uploadPolicy))
                .isInstanceOf(NullPointerException.class).hasMessage("properties");
        assertThatThrownBy(() -> new RequestSizeFilter(props, null, uploadPolicy))
                .isInstanceOf(NullPointerException.class).hasMessage("errors");
        assertThatThrownBy(() -> new RequestSizeFilter(props, resolver, null))
                .isInstanceOf(NullPointerException.class).hasMessage("uploadPolicy");
    }

    @Test
    @DisplayName("McpHttpExceptionAdvice keeps Allow, Accept and Accept-Patch of a standard error and forwards no other header of it")
    void mcpHttpExceptionAdviceForwardsOnlyTheHeadersOfAProblem() throws Exception {
        McpHttpExceptionAdvice advice = new McpHttpExceptionAdvice(
                new MessageSourceAccessor(new StaticMessageSource(), Locale.ENGLISH), UUID::randomUUID);
        ServletWebRequest webRequest = new ServletWebRequest(new MockHttpServletRequest("POST", "/mcp"));

        ResponseEntity<Object> methodNotAllowed = advice.handleException(
                new HttpRequestMethodNotSupportedException("DELETE", List.of("GET", "POST")), webRequest);
        assertThat(methodNotAllowed).isNotNull();
        assertThat(methodNotAllowed.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(methodNotAllowed.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(methodNotAllowed.getHeaders().getAllow()).containsExactly(HttpMethod.GET, HttpMethod.POST);

        ResponseEntity<Object> unsupported = advice.handleException(new HttpMediaTypeNotSupportedException(
                MediaType.TEXT_PLAIN, List.of(MediaType.APPLICATION_JSON), HttpMethod.PATCH), webRequest);
        assertThat(unsupported).isNotNull();
        assertThat(unsupported.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        assertThat(unsupported.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(unsupported.getHeaders().getAccept()).containsExactly(MediaType.APPLICATION_JSON);
        assertThat(unsupported.getHeaders().getAcceptPatch()).containsExactly(MediaType.APPLICATION_JSON);

        ResponseEntity<Object> notAcceptable = advice.handleException(
                new HttpMediaTypeNotAcceptableException(List.of(MediaType.APPLICATION_JSON)), webRequest);
        assertThat(notAcceptable).isNotNull();
        assertThat(notAcceptable.getStatusCode()).isEqualTo(HttpStatus.NOT_ACCEPTABLE);
        assertThat(notAcceptable.getHeaders().getAccept()).containsExactly(MediaType.APPLICATION_JSON);

        ErrorResponseException withOtherHeaders = new ErrorResponseException(HttpStatus.BAD_REQUEST);
        withOtherHeaders.getHeaders().setLocation(URI.create("https://elsewhere.example/next"));
        withOtherHeaders.getHeaders().set("X-Other", "value");
        withOtherHeaders.getHeaders().setAllow(Set.of(HttpMethod.GET));
        ResponseEntity<Object> otherHeaders = advice.handleException(withOtherHeaders, webRequest);
        assertThat(otherHeaders).isNotNull();
        assertThat(otherHeaders.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(otherHeaders.getBody()).isInstanceOf(ProblemDetail.class);
        assertThat(otherHeaders.getHeaders().headerNames())
                .containsExactlyInAnyOrder(HttpHeaders.CONTENT_TYPE, HttpHeaders.ALLOW);
        assertThat(otherHeaders.getHeaders().getLocation()).isNull();
        assertThat(otherHeaders.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
    }

    @Test
    @DisplayName("McpHttpExceptionAdvice formats 413, MaxUploadSizeExceededException, non-ProblemDetail bodies, and 500 with traceId")
    void mcpHttpExceptionAdviceFormatsProblemsAndPreservesNonProblemBodies() {
        StaticMessageSource ms = new StaticMessageSource();
        ms.addMessage(McpHttpCode.PAYLOAD_TOO_LARGE.messageKey(), Locale.ENGLISH, "Request payload too large.");
        ms.addMessage(McpHttpCode.INTERNAL_ERROR.messageKey(), Locale.ENGLISH, "Unexpected server error.");
        UUID fixedId = UUID.fromString("11111111-2222-3333-4444-555555555555");
        McpHttpExceptionAdvice advice = new McpHttpExceptionAdvice(
                new MessageSourceAccessor(ms, Locale.ENGLISH), () -> fixedId);

        ResponseEntity<Object> tooLarge = advice.tooLarge(new RequestTooLargeException());
        assertThat(tooLarge.getStatusCode()).isEqualTo(HttpStatus.CONTENT_TOO_LARGE);
        assertThat(tooLarge.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        ProblemDetail tooLargeBody = (ProblemDetail) tooLarge.getBody();
        assertThat(tooLargeBody).isNotNull();
        assertThat(tooLargeBody.getProperties()).containsEntry("code", "PAYLOAD_TOO_LARGE");

        ServletWebRequest webRequest = new ServletWebRequest(new MockHttpServletRequest("POST", "/attachments/upload-chunk"));
        ResponseEntity<Object> maxUpload = advice.handleExceptionInternal(
                new MaxUploadSizeExceededException(1024L),
                ProblemDetail.forStatus(HttpStatus.CONTENT_TOO_LARGE),
                new HttpHeaders(),
                HttpStatus.CONTENT_TOO_LARGE,
                webRequest);
        assertThat(maxUpload).isNotNull();
        assertThat(maxUpload.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        ProblemDetail maxUploadBody = (ProblemDetail) maxUpload.getBody();
        assertThat(maxUploadBody).isNotNull();
        assertThat(maxUploadBody.getProperties()).containsEntry("code", "PAYLOAD_TOO_LARGE");

        ResponseEntity<Object> mediaTypeProblem = advice.handleExceptionInternal(
                new HttpMediaTypeNotSupportedException("bad type"),
                ProblemDetail.forStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE),
                new HttpHeaders(),
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                webRequest);
        assertThat(mediaTypeProblem).isNotNull();
        assertThat(mediaTypeProblem.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        ProblemDetail mediaTypeBody = (ProblemDetail) mediaTypeProblem.getBody();
        assertThat(mediaTypeBody).isNotNull();
        assertThat(mediaTypeBody.getProperties()).isNull();

        ResponseEntity<Object> plainBody = advice.handleExceptionInternal(
                new IllegalStateException("plain"),
                "plain-string-body",
                new HttpHeaders(),
                HttpStatus.BAD_REQUEST,
                webRequest);
        assertThat(plainBody).isNotNull();
        assertThat(plainBody.getBody()).isEqualTo("plain-string-body");

        ResponseEntity<Object> unexpected = advice.unexpected(new IllegalStateException("sensitive internal message"));
        assertThat(unexpected.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(unexpected.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        ProblemDetail internalBody = (ProblemDetail) unexpected.getBody();
        assertThat(internalBody).isNotNull();
        assertThat(internalBody.getDetail()).isEqualTo("Unexpected server error.");
        assertThat(internalBody.getProperties())
                .containsEntry("code", "INTERNAL_ERROR")
                .containsEntry("traceId", fixedId.toString());
    }

    @Test
    @DisplayName("AgentTokenProvider validates token length without leaking secret, supports bearer tokens only, and authenticates constant-time")
    void agentTokenProviderBoundariesAndAuthentication() {
        for (String invalid : new String[] {null, "                ", "short-15-chars!"}) {
            LedgerMcpProperties bad = TestMcpProperties.of(invalid, List.of("127.0.0.1"), List.of(),
                    DataSize.ofMegabytes(1), Duration.ofSeconds(5));
            assertThatThrownBy(() -> new AgentTokenProvider(bad))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("ledger.mcp.token")
                    .hasMessageNotContaining("short-15-chars!");
        }

        AgentTokenProvider provider = new AgentTokenProvider(properties(DataSize.ofMegabytes(1)));
        assertThat(provider.supports(BearerTokenAuthenticationToken.class)).isTrue();
        assertThat(provider.supports(UsernamePasswordAuthenticationToken.class)).isFalse();

        Authentication auth = provider.authenticate(new BearerTokenAuthenticationToken(VALID_TOKEN));
        assertThat(auth.isAuthenticated()).isTrue();
        assertThat(auth.getName()).isEqualTo("agent");
        assertThat(auth.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_AGENT");

        assertThatThrownBy(() -> provider.authenticate(new BearerTokenAuthenticationToken("wrong-token-0123")))
                .isInstanceOf(BadCredentialsException.class);
    }

    @Test
    @DisplayName("TransportOriginAuthorization permits absent or single allowed origin case-insensitively and denies disallowed or duplicate origins")
    void transportOriginAuthorizationBranches() {
        LedgerMcpProperties props = TestMcpProperties.of(VALID_TOKEN, List.of("127.0.0.1"),
                List.of("http://localhost:3000"), DataSize.ofMegabytes(1), Duration.ofSeconds(5));
        TransportOriginAuthorization authz = new TransportOriginAuthorization(props);

        MockHttpServletRequest noOrigin = new MockHttpServletRequest("POST", "/mcp");
        assertThat(checkOrigin(authz, noOrigin).isGranted()).isTrue();

        MockHttpServletRequest allowedMixedCase = new MockHttpServletRequest("POST", "/mcp");
        allowedMixedCase.addHeader(HttpHeaders.ORIGIN, "HTTP://LOCALHOST:3000");
        assertThat(checkOrigin(authz, allowedMixedCase).isGranted()).isTrue();

        MockHttpServletRequest disallowed = new MockHttpServletRequest("POST", "/mcp");
        disallowed.addHeader(HttpHeaders.ORIGIN, "https://evil.example");
        assertThat(checkOrigin(authz, disallowed).isGranted()).isFalse();

        MockHttpServletRequest duplicateAllowed = new MockHttpServletRequest("POST", "/mcp");
        duplicateAllowed.addHeader(HttpHeaders.ORIGIN, "http://localhost:3000");
        duplicateAllowed.addHeader(HttpHeaders.ORIGIN, "http://localhost:3000");
        assertThat(checkOrigin(authz, duplicateAllowed).isGranted()).isFalse();
    }

    private static AuthorizationDecision checkOrigin(TransportOriginAuthorization authz, MockHttpServletRequest req) {
        return authz.authorize(() -> null, new RequestAuthorizationContext(req));
    }

    private static LedgerMcpProperties properties(DataSize maxSize) {
        return TestMcpProperties.of(VALID_TOKEN, List.of("127.0.0.1"), List.of(), maxSize, Duration.ofSeconds(5));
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

    /** The provider of a server without attachments: the upload policy bean does not exist. */
    private static ObjectProvider<AttachmentUploadPolicy> noAttachments() {
        return new StaticListableBeanFactory().getBeanProvider(AttachmentUploadPolicy.class);
    }
}
