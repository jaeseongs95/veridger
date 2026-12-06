// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import jakarta.validation.constraints.AssertTrue;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;
import org.veridger.application.oauth.OAuthUriPolicy;

/**
 * Settings for the Admin Web OAuth 2.1 consent and management screens ({@code ledger.admin.oauth.*}).
 *
 * @param mcpResourceUrl canonical public URL of the MCP resource endpoint (RFC 8707 {@code resource} target, e.g.
 *                       {@code http://127.0.0.1:8765/mcp} or {@code https://mcp.example.com/mcp})
 */
@Validated
@ConfigurationProperties(prefix = "ledger.admin.oauth")
public record OAuthUiProperties(
        @DefaultValue("http://127.0.0.1:8765/mcp") String mcpResourceUrl) {

    @AssertTrue(message = "ledger.admin.oauth.mcp-resource-url must be an https URL (plain http for a loopback host only)"
            + " without query, fragment, or user information")
    public boolean isMcpResourceUrlUsable() {
        return OAuthUriPolicy.canonicalHttpUri(mcpResourceUrl).isPresent();
    }
}
