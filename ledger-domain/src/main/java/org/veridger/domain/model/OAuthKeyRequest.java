// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;

/**
 * Owner-recorded request to rotate the active OAuth signing key on the next MCP server startup ({@code oauth_key_request}).
 * The admin web only records this request; private key material is generated solely by the MCP server inside its key directory.
 */
public record OAuthKeyRequest(String id, String requestedBy, Instant requestedAt, @Nullable Instant fulfilledAt,
        @Nullable String newKeyId, @Nullable String note) implements SelfConsistent {

    public OAuthKeyRequest {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(requestedBy, "requestedBy");
        Objects.requireNonNull(requestedAt, "requestedAt");
    }

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when((fulfilledAt == null) != (newKeyId == null), "new_key_id", ValidationReason.REQUIRED_WHEN_SET, "fulfilled_at")
                .list();
    }

    public boolean isPending() {
        return fulfilledAt == null;
    }
}
