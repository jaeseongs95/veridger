// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import java.util.Objects;
import org.jspecify.annotations.NullMarked;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.web.BoundedBodyFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * The request body limit of the endpoints whose body is read before the caller is authenticated (OAuth and the CI API): always
 * {@code ledger.mcp.max-request-size}. The larger manifests that {@link RequestSizeFilter} makes room for arrive only in calls
 * of the MCP endpoint.
 *
 * <p>The filter is a component; {@code McpWebConfiguration} registers it (URL patterns and order).
 */
@Component
@NullMarked
public final class PublicRequestSizeFilter extends BoundedBodyFilter {

    public PublicRequestSizeFilter(LedgerMcpProperties properties,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors) {
        super(Objects.requireNonNull(properties, "properties").maxRequestSize().toBytes(), errors);
    }

    @Override
    protected Exception tooLarge() {
        return new RequestTooLargeException();
    }
}
