// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.security;

import java.util.Objects;
import org.jspecify.annotations.NullMarked;
import org.veridger.application.attachment.AttachmentUploadPolicy;
import org.veridger.mcp.config.LedgerMcpProperties;
import org.veridger.web.BoundedBodyFilter;
import org.veridger.web.RequestBodyLimit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * The request body limit of the MCP endpoint, {@code ledger.mcp.max-request-size}: the shared {@link BoundedBodyFilter} (where the
 * reasons for a filter of ours and the reading of a body without a length are written down) with the refusal of this server,
 * {@link RequestTooLargeException}, which the one HTTP error advice renders as 413. When attachments are configured and the
 * manifest of an upload may be larger than the default limit, the limit is raised to the manifest limit plus the envelope of the
 * call, unless the operator set a limit below the default. The other endpoints have {@link PublicRequestSizeFilter}.
 *
 * <p>The filter is a component; {@code McpWebConfiguration} registers it (URL pattern and order).
 */
@Component
@NullMarked
public final class RequestSizeFilter extends BoundedBodyFilter {

    private static final long DEFAULT_MAX_BYTES = 1024L * 1024L;
    private static final long MANIFEST_ENVELOPE_HEADROOM = 64L * 1024L;

    private final ObjectProvider<AttachmentUploadPolicy> uploadPolicy;

    /**
     * @param uploadPolicy the manifest size policy of the attachments; the bean exists only when attachments are
     *                     configured ({@code ledger.attachments.directory}), so without it the limit stays
     *                     {@code ledger.mcp.max-request-size}
     */
    public RequestSizeFilter(LedgerMcpProperties properties,
            @Qualifier("handlerExceptionResolver") HandlerExceptionResolver errors,
            ObjectProvider<AttachmentUploadPolicy> uploadPolicy) {
        super(Objects.requireNonNull(properties, "properties").maxRequestSize().toBytes(), errors);
        this.uploadPolicy = Objects.requireNonNull(uploadPolicy, "uploadPolicy");
    }

    @Override
    protected long limit() {
        long maxBytes = maxBytes();
        if (maxBytes < DEFAULT_MAX_BYTES) {
            return maxBytes;
        }
        AttachmentUploadPolicy policy = uploadPolicy.getIfAvailable();
        if (policy == null) {
            return maxBytes;
        }
        int manifestKiB = policy.manifestLimitKiB();
        if (manifestKiB <= 1024) {
            return maxBytes;
        }
        // the shared filter accepts no configured limit above RequestBodyLimit.MAX_BYTES, so the bounds are in order
        return Math.clamp((long) manifestKiB * 1024L + MANIFEST_ENVELOPE_HEADROOM, maxBytes, RequestBodyLimit.MAX_BYTES);
    }

    @Override
    protected Exception tooLarge() {
        return new RequestTooLargeException();
    }
}
