// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.jspecify.annotations.NullMarked;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;

/**
 * The refusals of the MCP chain that are not the bearer challenge itself. The CSRF filter answers a request without a
 * bearer token before any authentication runs: when nobody is signed in and the request carries no cookie (a client that is
 * not a browser), that refusal is the bearer challenge (401) of the entry point, as for any request without a token. A
 * request with a cookie (what a browser attaches by itself), one of an authenticated caller, and any other refusal get 403.
 */
@NullMarked
final class McpAccessDeniedHandler implements AccessDeniedHandler {

    private final AuthenticationEntryPoint bearerEntryPoint;
    private final AccessDeniedHandler forbidden = new AccessDeniedHandlerImpl();

    McpAccessDeniedHandler(AuthenticationEntryPoint bearerEntryPoint) {
        this.bearerEntryPoint = bearerEntryPoint;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
            throws IOException, ServletException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean unauthenticated = auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken;
        boolean hasCookies = request.getCookies() != null && request.getCookies().length > 0;
        if (denied instanceof CsrfException && unauthenticated && !hasCookies) {
            bearerEntryPoint.commence(request, response,
                    new InsufficientAuthenticationException("Bearer token required", denied));
            return;
        }
        forbidden.handle(request, response, denied);
    }
}
