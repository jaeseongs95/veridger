// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.client.mcp.OAuthCallbacks;
import org.veridger.hook.resident.mcp.AgentAccess;

/**
 * Lets a request through only if it knows the secret of this start of the program (HTTP Basic authentication with the
 * secret as the password). The loopback address is open to every account of the PC, so this is what keeps another user from calling
 * the program: the secret is in the address file, which belongs to its owner alone. The comparison takes the same time whatever
 * the first differing byte is ({@link MessageDigest#isEqual}); a failed request says nothing about the secret and is not logged
 * with it.
 *
 * <p>A page in a browser of this PC can send requests to the loopback address too, and the browser names the page in the header
 * {@code Origin}. The clients of this program are no browsers, so a request with that header is refused.
 *
 * <p>Two paths are not for those clients. The MCP address of the agents has another secret: {@link AgentAccess} decides on it. The
 * redirect address of a sign-in is for the browser, which knows none: it is open while a sign-in waits, and
 * {@link OAuthCallbacks} decides what counts there.
 */
@Component
final class SecretFilter extends HttpFilter {

    @Serial
    private static final long serialVersionUID = 1L;
    private static final String CHALLENGE = "Basic realm=\"ledger-client-hook\"";
    private static final String USER = "hook";

    private final byte[] expected;
    private final transient AgentAccess agents;
    private final transient OAuthCallbacks callbacks;

    SecretFilter(ResidentSecret secret, AgentAccess agents, OAuthCallbacks callbacks) {
        this.agents = agents;
        this.callbacks = callbacks;
        this.expected = ("Basic " + Base64.getEncoder().encodeToString((USER + ":" + secret.value()).getBytes(StandardCharsets.UTF_8)))
                .getBytes(StandardCharsets.UTF_8);
    }

    /** Whether the value of the header {@code Authorization} is the user of the hook with the secret. */
    boolean admits(@Nullable String authorization) {
        return authorization != null && MessageDigest.isEqual(expected, authorization.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (AgentAccess.PATH.equals(request.getServletPath())) {
            if (agents.admits(request, response)) {
                chain.doFilter(request, response);
            }
        } else if (OAuthCallbacks.PATH.equals(request.getServletPath()) && callbacks.expected()) {
            chain.doFilter(request, response);
        } else if (request.getHeader("Origin") != null) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        } else if (admits(request.getHeader("Authorization"))) {
            chain.doFilter(request, response);
        } else {
            response.setHeader("WWW-Authenticate", CHALLENGE);
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        }
    }
}
