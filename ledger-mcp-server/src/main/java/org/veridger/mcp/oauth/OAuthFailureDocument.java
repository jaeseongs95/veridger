// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.jspecify.annotations.NullMarked;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * The document of a failure that left a filter of the OAuth endpoints. The dispatcher never saw it, so on the error
 * dispatch it is given to the error advice of the server, as if it had been thrown by a handler of the path.
 */
@NullMarked
final class OAuthFailureDocument implements Filter {

    private final HandlerExceptionResolver errors;

    OAuthFailureDocument(HandlerExceptionResolver errors) {
        this.errors = errors;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (request.getAttribute(OAuthRequestGate.ENTERED) == null
                || !(request.getAttribute(RequestDispatcher.ERROR_EXCEPTION) instanceof Exception failure)
                || errors.resolveException(atItsPath((HttpServletRequest) request), (HttpServletResponse) response,
                        null, failure) == null) {
            chain.doFilter(request, response);
        }
    }

    /** The problem document names the path of the request, which on the error dispatch is that of the error page. */
    private static HttpServletRequest atItsPath(HttpServletRequest request) {
        return new HttpServletRequestWrapper(request) {
            @Override
            public String getRequestURI() {
                return request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String path
                        ? path : super.getRequestURI();
            }
        };
    }
}
