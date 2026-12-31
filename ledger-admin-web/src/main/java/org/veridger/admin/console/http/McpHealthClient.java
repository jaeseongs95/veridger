// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console.http;

import java.net.URI;
import java.net.http.HttpTimeoutException;
import java.util.Objects;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.health.contributor.Status;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.veridger.admin.app.LedgerAdminProperties;
import org.veridger.admin.app.WebAddress;
import org.veridger.admin.console.McpStatus;

/**
 * Asks the MCP server whether it is up: one {@code GET} of exactly the configured health URL (never a URL from a
 * request) with the configured Spring {@code RestClient} bean, connect and read time limits from the configuration, and
 * nothing secret in the request. Whatever happens, the answer is a {@link McpStatus}; the page still renders.
 */
@Component
@Slf4j
public class McpHealthClient {

    /** The body of the health endpoint; only the status is read. */
    record HealthBody(String status) {
    }

    private final @Nullable URI url;
    private final RestClient client;

    public McpHealthClient(LedgerAdminProperties properties,
            @Qualifier("mcpHealthRestClient") RestClient client) {
        String configured = properties.mcp().healthUrl();
        // the settings are checked at the start; a failure here names the setting and never the address
        this.url = StringUtils.hasText(configured) ? WebAddress.requestTarget(configured)
                .orElseThrow(() -> new IllegalArgumentException("ledger.admin.mcp.health-url is not usable")) : null;
        this.client = client;
    }

    public McpStatus status() {
        if (url == null) {
            return new McpStatus(McpStatus.State.NOT_CONFIGURED, McpStatus.Reason.NONE);
        }
        try {
            HealthBody body = client.get().uri(url).retrieve().body(HealthBody.class);
            return body != null && Objects.equals(Status.UP.getCode(), body.status())
                    ? new McpStatus(McpStatus.State.UP, McpStatus.Reason.NONE)
                    : new McpStatus(McpStatus.State.DOWN, McpStatus.Reason.REPORTS_DOWN);
        } catch (ResourceAccessException e) {
            LOG.warn("the MCP health check could not reach the server", e);
            return new McpStatus(McpStatus.State.DOWN,
                    e.getCause() instanceof HttpTimeoutException ? McpStatus.Reason.TIMEOUT
                            : McpStatus.Reason.UNREACHABLE);
        } catch (RestClientResponseException e) {
            LOG.warn("the MCP health check got an error status", e);
            return new McpStatus(McpStatus.State.DOWN, McpStatus.Reason.HTTP_ERROR);
        } catch (RestClientException e) {
            LOG.warn("the MCP health check got an answer that is not a health body", e);
            return new McpStatus(McpStatus.State.DOWN, McpStatus.Reason.INVALID_ANSWER);
        }
    }
}
