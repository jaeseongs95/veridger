// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * The request with the body that {@link BoundedBodyFilter} read: the handler reads it again from memory, as a stream or as text, and
 * sees its length. The filter consumed the body of the container's request, which therefore no longer parses a form body (Tomcat
 * parses only the query string once the stream was taken): the parameters of a form are the query parameters of the container
 * followed by the ones the filter decoded from the body. Without a form body the parameters are those of the container.
 */
final class BufferedBodyRequest extends HttpServletRequestWrapper {

    private final byte[] body;
    private final Charset charset;
    private final @Nullable Map<String, List<String>> form;
    private @Nullable Map<String, String[]> parameters;

    /**
     * @param form the decoded parameters of the body, {@code null} when the body is not a form
     */
    BufferedBodyRequest(HttpServletRequest request, byte[] body, Charset charset, @Nullable Map<String, List<String>> form) {
        super(request);
        this.body = body;
        this.charset = charset;
        this.form = form;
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

    /** A copy of the parameters: a caller that changes the map or a value of it changes nothing that another caller reads. */
    @Override
    public Map<String, String[]> getParameterMap() {
        Map<String, String[]> copy = new LinkedHashMap<>();
        parameters().forEach((name, values) -> copy.put(name, values.clone()));
        return Collections.unmodifiableMap(copy);
    }

    /** The parameters, decoded once; never handed out, since its arrays are not copies. */
    private Map<String, String[]> parameters() {
        Map<String, List<String>> decoded = form;
        if (decoded == null) {
            return super.getParameterMap();
        }
        Map<String, String[]> known = parameters;
        if (known == null) {
            Map<String, List<String>> merged = new LinkedHashMap<>();
            super.getParameterMap().forEach((name, values) -> merged.put(name, new ArrayList<>(Arrays.asList(values))));
            decoded.forEach((name, values) -> merged.computeIfAbsent(name, _ -> new ArrayList<>()).addAll(values));
            Map<String, String[]> built = new LinkedHashMap<>();
            merged.forEach((name, values) -> built.put(name, values.toArray(String[]::new)));
            known = Collections.unmodifiableMap(built);
            parameters = known;
        }
        return known;
    }

    @Override
    public @Nullable String getParameter(String name) {
        String[] values = parameters().get(name);
        return values == null || values.length == 0 ? null : values[0];
    }

    @Override
    public String @Nullable [] getParameterValues(String name) {
        String[] values = parameters().get(name);
        return values == null ? null : values.clone();
    }

    @Override
    public Enumeration<String> getParameterNames() {
        return Collections.enumeration(parameters().keySet());
    }
}
