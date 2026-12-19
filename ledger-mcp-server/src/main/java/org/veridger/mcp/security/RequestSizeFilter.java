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
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.springframework.beans.factory.ObjectProvider;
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
@NullMarked
public final class RequestSizeFilter extends OncePerRequestFilter {

    private static final long DEFAULT_MAX_BYTES = 1024L * 1024L;
    private static final long MANIFEST_ENVELOPE_HEADROOM = 64L * 1024L;

    private final long maxBytes;
    private final HandlerExceptionResolver errors;
    private final ObjectProvider<AttachmentUploadPolicy> uploadPolicy;

    /**
     * @param uploadPolicy the manifest size policy of the attachments; the bean exists only when attachments are
     *                     configured ({@code ledger.attachments.directory}), so without it the limit stays
     *                     {@code ledger.mcp.max-request-size}
     */
    public RequestSizeFilter(LedgerMcpProperties properties,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors,
            ObjectProvider<AttachmentUploadPolicy> uploadPolicy) {
        this.maxBytes = Objects.requireNonNull(properties, "properties").maxRequestSize().toBytes();
        this.errors = Objects.requireNonNull(errors, "errors");
        this.uploadPolicy = Objects.requireNonNull(uploadPolicy, "uploadPolicy");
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

    private byte @Nullable [] readUnknownLengthBody(HttpServletRequest request) throws IOException {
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
        if (maxBytes < DEFAULT_MAX_BYTES) {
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
        // maxBytes is at most Integer.MAX_VALUE - 1 (validated by LedgerMcpProperties), so the bounds are in order
        return Math.clamp((long) manifestKiB * 1024L + MANIFEST_ENVELOPE_HEADROOM, maxBytes, Integer.MAX_VALUE - 1L);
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
        private @Nullable Map<String, String[]> cachedParameters;

        BufferedBodyRequest(HttpServletRequest request, byte[] body, Charset charset) {
            super(request);
            this.body = body;
            this.charset = charset;
        }

        @Override
        public int getContentLength() {
            return body.length;
        }

        @Override
        public long getContentLengthLong() {
            return body.length;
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

        @Override
        public Map<String, String[]> getParameterMap() {
            if (!isFormUrlEncoded()) {
                return super.getParameterMap();
            }
            if (cachedParameters == null) {
                cachedParameters = mergeFormParameters();
            }
            return cachedParameters;
        }

        @Override
        public @Nullable String getParameter(String name) {
            String[] values = getParameterValues(name);
            return values != null && values.length > 0 ? values[0] : null;
        }

        @Override
        public String @Nullable [] getParameterValues(String name) {
            String[] values = getParameterMap().get(name);
            return values == null ? null : values.clone();
        }

        @Override
        public Enumeration<String> getParameterNames() {
            return Collections.enumeration(getParameterMap().keySet());
        }

        private boolean isFormUrlEncoded() {
            String contentType = getContentType();
            if (contentType == null || contentType.isBlank()) {
                return false;
            }
            return MediaType.APPLICATION_FORM_URLENCODED.isCompatibleWith(MediaType.parseMediaType(contentType));
        }

        private Map<String, String[]> mergeFormParameters() {
            Map<String, List<String>> merged = new LinkedHashMap<>();
            super.getParameterMap().forEach((name, values) -> merged.put(name, new ArrayList<>(Arrays.asList(values))));
            String raw = charset.decode(ByteBuffer.wrap(body)).toString();
            if (!raw.isEmpty()) {
                for (String pair : raw.split("&", -1)) {
                    if (pair.isEmpty()) {
                        continue;
                    }
                    int eq = pair.indexOf('=');
                    String rawName = eq >= 0 ? pair.substring(0, eq) : pair;
                    String rawValue = eq >= 0 ? pair.substring(eq + 1) : "";
                    String name = URLDecoder.decode(rawName, charset);
                    String value = URLDecoder.decode(rawValue, charset);
                    merged.computeIfAbsent(name, ignored -> new ArrayList<>()).add(value);
                }
            }
            Map<String, String[]> result = new LinkedHashMap<>(merged.size());
            merged.forEach((name, values) -> result.put(name, values.toArray(String[]::new)));
            return Collections.unmodifiableMap(result);
        }
    }
}
