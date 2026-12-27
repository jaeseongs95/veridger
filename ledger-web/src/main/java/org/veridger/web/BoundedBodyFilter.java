// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.IllegalCharsetNameException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnsupportedCharsetException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Refuses a request whose body is larger than the limit, before the handler reads it: by the declared {@code Content-Length}, or,
 * for a body that is sent in chunks and declares no length, by reading at most the limit plus one byte. A body without a declared
 * length that is within the limit is handed on from memory ({@link BufferedBodyRequest}: the stream, the text, the length and the
 * parameters of a form); nothing beyond the limit is read. A body with a declared length within the limit is not touched.
 *
 * <p>Why a filter and not the settings of the container: Tomcat 11 limits only what it parses itself.
 * {@code server.tomcat.max-http-form-post-size} (the connector's {@code maxPostSize}) applies when the container parses the
 * parameters of an {@code application/x-www-form-urlencoded} or a multipart body
 * ({@code org.apache.catalina.connector.Request#doParseParameters} and {@code #readChunkedPostBody}); a JSON body that the handler
 * reads from the stream is never measured against it. {@code server.tomcat.max-swallow-size} is the number of bytes the
 * container reads and drops of a body that the application left unread before it closes the connection
 * ({@code IdentityInputFilter#end}, {@code ChunkedInputFilter#end}); it limits nothing that the handler reads.
 *
 * <p>The filter writes no answer itself: a refusal goes to the {@link HandlerExceptionResolver} of the dispatcher, whose one
 * HTTP error advice in each server renders it. A body over the limit is refused with what {@link #tooLarge()} returns. A
 * {@code Content-Type} or a charset that cannot be read is {@link HttpMediaTypeNotSupportedException} (415). A form body sent without
 * a length is an {@link ErrorResponseException} with 400, as the container answers the same body sent with a length, when it is not a
 * valid form ({@link FormBody}) or holds more parameters than the container takes ({@link #MAX_PARAMETERS}).
 */
public abstract class BoundedBodyFilter extends OncePerRequestFilter {

    /**
     * The most parameters a request may have, of its query and of a form body together: the {@code maxParameterCount} of the
     * connector of Tomcat 11, which {@code server.tomcat.max-parameter-count} sets and neither server changes. The container
     * applies it to a form body sent with a length; this filter applies it to one sent without.
     */
    public static final int MAX_PARAMETERS = 1000;

    private final long maxBytes;
    private final HandlerExceptionResolver errors;

    /**
     * @param maxBytes the configured limit, {@link RequestBodyLimit#MIN_BYTES} to {@link RequestBodyLimit#MAX_BYTES}; another value
     *                 is refused here, so a filter that exists can enforce its limit on every request
     * @param errors   the resolver that renders the refusals
     */
    protected BoundedBodyFilter(long maxBytes, HandlerExceptionResolver errors) {
        this.maxBytes = RequestBodyLimit.require(maxBytes);
        this.errors = errors;
    }

    /** The configured limit. */
    protected final long maxBytes() {
        return maxBytes;
    }

    /**
     * The limit of {@code request}: the configured one unless a server raises it. It is asked only for a body that is larger than
     * the configured limit, by its declared length or, without one, by what was read of it, so a server may look the raised limit up
     * without paying for that on a request without a body. It must be between the configured limit and
     * {@link RequestBodyLimit#MAX_BYTES}.
     */
    protected long limit(HttpServletRequest request) {
        return maxBytes;
    }

    /** The exception that the advice of the server renders as 413. */
    protected abstract Exception tooLarge();

    @Override
    protected final void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        MediaType type;
        Charset charset;
        try {
            type = mediaType(request);
        } catch (InvalidMediaTypeException invalid) {
            errors.resolveException(request, response, null,
                    new HttpMediaTypeNotSupportedException("Invalid Content-Type: " + invalid.getMessage()));
            return;
        }
        try {
            charset = charset(request, type);
        } catch (IllegalCharsetNameException | UnsupportedCharsetException invalid) {
            errors.resolveException(request, response, null,
                    new HttpMediaTypeNotSupportedException("Unsupported character encoding: " + invalid.getMessage()));
            return;
        }
        long declared = request.getContentLengthLong();
        if (declared > maxBytes && declared > checkedLimit(request)) {
            errors.resolveException(request, response, null, tooLarge());
            return;
        }
        if (declared >= 0) {
            chain.doFilter(request, response);
            return;
        }
        byte[] body = readWithinLimit(request);
        if (body == null) {
            errors.resolveException(request, response, null, tooLarge());
            return;
        }
        if (body.length == 0) {
            chain.doFilter(request, response);
            return;
        }
        Map<String, List<String>> form = null;
        if (type != null && MediaType.APPLICATION_FORM_URLENCODED.equalsTypeAndSubtype(type)) {
            // the body was taken, so the container reads only the query: its parameters count against the same number
            int queryParameters = request.getParameterMap().values().stream().mapToInt(values -> values.length).sum();
            form = FormBody.parse(body, charset, Math.max(0, MAX_PARAMETERS - queryParameters));
            if (form == null) {
                errors.resolveException(request, response, null, new ErrorResponseException(HttpStatus.BAD_REQUEST));
                return;
            }
        }
        chain.doFilter(new BufferedBodyRequest(request, body, charset, form), response);
    }

    /**
     * The body of a request that declares no length, or null when it is over the limit of the request. First the configured limit
     * plus one byte is read; only a body that reaches that far needs the limit of the request, and then the rest up to it is read.
     */
    private byte @Nullable [] readWithinLimit(HttpServletRequest request) throws IOException {
        InputStream input = request.getInputStream();
        byte[] body = input.readNBytes(Math.toIntExact(maxBytes + 1));
        if (body.length <= maxBytes) {
            return body;
        }
        long limit = checkedLimit(request);
        byte[] rest = input.readNBytes(Math.toIntExact(limit + 1 - body.length));
        if (body.length + (long) rest.length > limit) {
            return null;
        }
        byte[] whole = Arrays.copyOf(body, body.length + rest.length);
        System.arraycopy(rest, 0, whole, body.length, rest.length);
        return whole;
    }

    private long checkedLimit(HttpServletRequest request) {
        long limit = limit(request);
        if (limit < maxBytes || limit > RequestBodyLimit.MAX_BYTES) {
            throw new IllegalStateException("the limit of a request must be between " + maxBytes + "B and "
                    + RequestBodyLimit.MAX_BYTES + "B, not " + limit + "B");
        }
        return limit;
    }

    private static @Nullable MediaType mediaType(HttpServletRequest request) {
        String contentType = request.getContentType();
        return contentType == null || contentType.isBlank() ? null : MediaType.parseMediaType(contentType);
    }

    /**
     * The charset of the body: the character encoding of the request (the container takes it from the {@code Content-Type} header
     * unless the application set one, which is the charset the container decodes a form with), else the charset parameter of the
     * header, else UTF-8.
     */
    private static Charset charset(HttpServletRequest request, @Nullable MediaType type) {
        String encoding = request.getCharacterEncoding();
        if (encoding != null) {
            return Charset.forName(encoding);
        }
        Charset fromHeader = type == null ? null : type.getCharset();
        return fromHeader == null ? StandardCharsets.UTF_8 : fromHeader;
    }
}
