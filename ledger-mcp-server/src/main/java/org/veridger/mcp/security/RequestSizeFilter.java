// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.Arrays;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Refuses a request whose body is larger than the configured size with 413, before the handler reads it: by the
 * declared {@code Content-Length}, or, for a body that is sent in chunks and declares no length, by reading at most
 * the limit plus one byte. A body within the limit is handed on from memory (at most the limit of one request);
 * nothing beyond the limit is read.
 *
 * <p>Why this is a filter of ours (principle 2.1): the connector settings do not apply. The Tomcat 11 HTTP connector
 * documentation (https://tomcat.apache.org/tomcat-11.0-doc/config/http.html) says {@code maxPostSize} is the limit
 * of a form POST that the container parses and {@code maxSwallowSize} the number of bytes it swallows of an aborted
 * upload; neither limits a JSON body that the handler reads itself. Spring's {@code ContentCachingRequestWrapper}
 * caches but does not limit what the handler reads. The refusal is not written here (principle 3.8): the filter only
 * raises {@link RequestTooLargeException}, which goes to the {@link HandlerExceptionResolver} of the dispatcher, which
 * hands it to the one HTTP error advice that builds the problem detail.
 *
 * <p>The filter is a component; {@code McpWebConfiguration} registers it (URL pattern and order).
 */
@Component
public final class RequestSizeFilter extends OncePerRequestFilter {

    private static final long DEFAULT_MAX_BYTES = 1024L * 1024L;
    private static final long MANIFEST_ENVELOPE_HEADROOM = 64L * 1024L;

    private final long maxBytes;
    private final HandlerExceptionResolver errors;
    private final ObjectProvider<AttachmentUploadPolicy> uploadPolicy;

    public RequestSizeFilter(LedgerMcpProperties properties,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        this(properties, errors, null);
    }

    @Autowired
    public RequestSizeFilter(LedgerMcpProperties properties,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors,
            ObjectProvider<AttachmentUploadPolicy> uploadPolicy) {
        this.maxBytes = properties.maxRequestSize().toBytes();
        this.errors = errors;
        this.uploadPolicy = uploadPolicy;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Charset charset;
        try {
            charset = resolveCharset(request);
        } catch (InvalidMediaTypeException | IllegalCharsetNameException | UnsupportedCharsetException invalid) {
            errors.resolveException(request, response, null,
                    new HttpMediaTypeNotSupportedException("Unsupported character encoding"));
            return;
        }
        long declared = request.getContentLengthLong();
        if (declared > maxBytes && declared > effectiveMaxBytes()) {
            refuse(request, response);
            return;
        }
        if (declared < 0) {
            byte[] body = readUnknownLengthBody(request);
            if (body == null) {
                refuse(request, response);
                return;
            }
            if (body.length > 0) {
                chain.doFilter(new BufferedBodyRequest(request, body, charset), response);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private byte[] readUnknownLengthBody(HttpServletRequest request) throws IOException {
        byte[] head = request.getInputStream().readNBytes(Math.toIntExact(maxBytes + 1));
        if (head.length <= maxBytes) {
            return head;
        }
        long effectiveLimit = effectiveMaxBytes();
        if (effectiveLimit <= maxBytes) {
            return null;
        }
        int remaining = Math.toIntExact(effectiveLimit - maxBytes);
        byte[] tail = request.getInputStream().readNBytes(remaining);
        if (tail.length == remaining) {
            return null;
        }
        byte[] combined = Arrays.copyOf(head, head.length + tail.length);
        System.arraycopy(tail, 0, combined, head.length, tail.length);
        return combined;
    }

    private long effectiveMaxBytes() {
        if (maxBytes < DEFAULT_MAX_BYTES || uploadPolicy == null) {
            return maxBytes;
        }
        AttachmentUploadPolicy policy = uploadPolicy.getIfAvailable();
        if (policy == null) {
            return maxBytes;
        }
        int manifestKiB = policy.manifestLimitKiB();
        if (manifestKiB <= 1024) {
            return maxBytes;
        }
        return Math.min(Integer.MAX_VALUE - 1L,
                Math.max(maxBytes, (long) manifestKiB * 1024L + MANIFEST_ENVELOPE_HEADROOM));
    }

    private static Charset resolveCharset(HttpServletRequest request) {
        Charset fromHeader = null;
        String contentType = request.getContentType();
        if (contentType != null && !contentType.isBlank()) {
            fromHeader = MediaType.parseMediaType(contentType).getCharset();
        }
        String encoding = request.getCharacterEncoding();
        Charset fromRequest = encoding == null ? null : Charset.forName(encoding);
        if (fromHeader != null) {
            return fromHeader;
        }
        return fromRequest == null ? StandardCharsets.UTF_8 : fromRequest;
    }

    private void refuse(HttpServletRequest request, HttpServletResponse response) {
        errors.resolveException(request, response, null, new RequestTooLargeException());
    }

    /** The request with the body that was read: the handler reads it again from memory. */
    private static final class BufferedBodyRequest extends HttpServletRequestWrapper {

        private final byte[] body;
        private final Charset charset;

        BufferedBodyRequest(HttpServletRequest request, byte[] body, Charset charset) {
            super(request);
            this.body = body;
            this.charset = charset;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream source = new ByteArrayInputStream(body);
            return new ServletInputStream() {

                @Override
                public int read() {
                    return source.read();
                }

                @Override
                public int read(byte[] buffer, int offset, int length) {
                    return source.read(buffer, offset, length);
                }

                @Override
                public boolean isFinished() {
                    return source.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener listener) {
                    throw new IllegalStateException("the body is read from memory, not asynchronously");
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), charset));
        }
    }
}
