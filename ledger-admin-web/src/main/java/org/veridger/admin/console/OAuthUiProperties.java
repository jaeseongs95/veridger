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
 * @param enabled        whether the admin web serves the OAuth authorization surface: the public authorization entry
 *                       ({@code /oauth/authorize}) and the consent and completion flow. Off by default: those routes answer
 *                       {@code 404} and nothing about them is open to an anonymous browser. The {@code /oauth} console of the
 *                       owner exists either way; it says whether this switch is on and registers clients beforehand.
 * @param mcpResourceUrl canonical public URL of the MCP resource endpoint (RFC 8707 {@code resource} target, e.g.
 *                       {@code http://127.0.0.1:8765/mcp} or {@code https://mcp.example.com/mcp})
 */
@Validated
@ConfigurationProperties(prefix = "ledger.admin.oauth")
public record OAuthUiProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("http://127.0.0.1:8765/mcp") String mcpResourceUrl) {

    /** The prefix of these settings (the annotation above names it as a literal, which the documentation check reads). */
    public static final String PREFIX = "ledger.admin.oauth";

    /** The name of the switch below {@link #PREFIX}, for the conditions of the beans that make up the OAuth surface. */
    public static final String ENABLED_PROPERTY = "enabled";

    @AssertTrue(message = "ledger.admin.oauth.mcp-resource-url must be an https URL (plain http for a loopback host only)"
            + " without query, fragment, or user information")
    public boolean isMcpResourceUrlUsable() {
        return OAuthUriPolicy.canonicalHttpUri(mcpResourceUrl).isPresent();
    }
}
