// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

/**
 * A request that carries an Origin header comes from a browser page; it is allowed only for an origin of the
 * configured list (the guard against a web page that reaches the local server). A request without an Origin is
 * not a browser request and passes.
 */
@Component
@NullMarked
public final class TransportOriginAuthorization implements AuthorizationManager<RequestAuthorizationContext> {

    private final Set<String> allowed;

    public TransportOriginAuthorization(LedgerMcpProperties properties) {
        this.allowed = Set.copyOf(properties.allowedOrigins().stream()
                .map(origin -> origin.toLowerCase(Locale.ROOT)).toList());
    }

    @Override
    public AuthorizationDecision authorize(Supplier<? extends @Nullable Authentication> authentication,
            RequestAuthorizationContext context) {
        return new AuthorizationDecision(allows(context.getRequest()));
    }

    /** Whether the request carries no Origin header, or exactly one that is on the configured list. */
    public boolean allows(HttpServletRequest request) {
        List<String> origins = Collections.list(request.getHeaders(HttpHeaders.ORIGIN));
        return origins.isEmpty()
                || (origins.size() == 1 && allowed.contains(origins.getFirst().toLowerCase(Locale.ROOT)));
    }
}
