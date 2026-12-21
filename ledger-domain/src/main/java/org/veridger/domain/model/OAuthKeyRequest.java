// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Owner-recorded request to rotate the active OAuth signing key on the next MCP server startup ({@code oauth_key_request}).
 * The admin web only records this request; private key material is generated solely by the MCP server inside its key directory.
 */
public record OAuthKeyRequest(String id, String requestedBy, Instant requestedAt, @Nullable Instant fulfilledAt,
        @Nullable String newKeyId, @Nullable String note) {

    public OAuthKeyRequest {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(requestedBy, "requestedBy");
        Objects.requireNonNull(requestedAt, "requestedAt");
    }

    public boolean isPending() {
        return fulfilledAt == null;
    }
}
