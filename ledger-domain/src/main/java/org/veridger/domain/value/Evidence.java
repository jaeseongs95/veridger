// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import org.jspecify.annotations.Nullable;

/** Evidence for a transition, including a finalized attachment when one is supplied. */
public record Evidence(@Nullable String uri, @Nullable Sha256 sha256, @Nullable String attachmentId) {

    public static final Evidence NONE = new Evidence(null, null);

    public Evidence {
        uri = TextRule.EVIDENCE_URI.optional(uri);
        attachmentId = VisibleText.hasVisibleGlyph(attachmentId)
                ? VisibleText.text("attachment_id", attachmentId, false, true) : null;
    }

    public Evidence(@Nullable String uri, @Nullable Sha256 sha256) {
        this(uri, sha256, null);
    }

    public static Evidence of(@Nullable String uri, @Nullable String sha256) {
        return of(uri, sha256, null);
    }

    public static Evidence of(@Nullable String uri, @Nullable String sha256, @Nullable String attachmentId) {
        return new Evidence(uri, VisibleText.hasVisibleGlyph(sha256) ? Sha256.of(sha256) : null, attachmentId);
    }

    public boolean provided() {
        return uri != null || attachmentId != null;
    }
}
