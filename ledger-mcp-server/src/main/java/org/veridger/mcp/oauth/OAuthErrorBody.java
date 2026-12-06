// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.oauth;

import com.fasterxml.jackson.annotation.JsonProperty;

/** RFC 6749 section 5.2 / RFC 7591 error response body. */
public record OAuthErrorBody(@JsonProperty("error") String error) {
}
