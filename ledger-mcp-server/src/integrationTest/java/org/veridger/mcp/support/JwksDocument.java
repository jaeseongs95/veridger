// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.veridger.application.oauth.OAuthKeyStore.JwkKey;

/** The key set of the server (RFC 7517), as a client reads it. */
public record JwksDocument(@JsonProperty("keys") List<JwkKey> keys) {
}
