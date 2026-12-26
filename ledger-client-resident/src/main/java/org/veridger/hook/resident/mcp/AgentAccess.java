// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;

/**
 * Who may send an MCP request to this program: a program of the owner that has the secret of the agents in its settings. The
 * loopback address is open to every account of the PC and to the pages in a browser, so a request that a page has sent (it has an
 * {@code Origin}) or that was sent to another name than the one of this PC (a name that was made to lead here) is refused before
 * its secret is looked at. The secret of the hook calls is not taken here, and the one of the agents nowhere else.
 *
 * <p>The address is there at the port of the connection only, which this program has opened for the agents. At the port of the hook
 * calls there is none: a program that has taken the port of the agents, and gets their requests, cannot pass them on to this one.
 */
@Component
@RequiredArgsConstructor
public final class AgentAccess {

    /** The path of the MCP address. */
    public static final String PATH = "/mcp";

    private final ServerConnections connections;

    /** Whether the request may go on; if not, the response has the status that refuses it. */
    public boolean admits(HttpServletRequest request, HttpServletResponse response) {
        ServerConnection connection = connections.current().orElse(null);
        if (connection == null || connection.port() != request.getLocalPort()) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            return false;
        }
        if (request.getHeader(HttpHeaders.ORIGIN) != null || !namesThisPc(request.getHeader(HttpHeaders.HOST))) {
            response.setStatus(HttpServletResponse.SC_FORBIDDEN);
            return false;
        }
        if (!knowsTheSecret(connection, request.getHeader(HttpHeaders.AUTHORIZATION))) {
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }
        return true;
    }

    private static boolean knowsTheSecret(ServerConnection connection, @Nullable String authorization) {
        return authorization != null && MessageDigest.isEqual(bytes("Bearer " + connection.agentSecret()), bytes(authorization));
    }

    private static boolean namesThisPc(@Nullable String host) {
        if (host == null) {
            return false;
        }
        int port = host.indexOf(':');
        String name = port < 0 ? host : host.substring(0, port);
        return AgentPort.HOST.equals(name) || "localhost".equalsIgnoreCase(name);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
