// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

/** Evidence for a transition, including a finalized attachment when one is supplied. */
public record Evidence(String uri, Sha256 sha256, String attachmentId) {

    public static final Evidence NONE = new Evidence(null, null);

    public Evidence {
        uri = TextRule.EVIDENCE_URI.optional(uri);
        attachmentId = attachmentId == null || attachmentId.isBlank() ? null : attachmentId.strip();
    }

    public Evidence(String uri, Sha256 sha256) {
        this(uri, sha256, null);
    }

    public static Evidence of(String uri, String sha256) {
        return of(uri, sha256, null);
    }

    public static Evidence of(String uri, String sha256, String attachmentId) {
        return new Evidence(uri, sha256 == null || sha256.isBlank() ? null : Sha256.of(sha256), attachmentId);
    }

    public boolean provided() {
        return uri != null || attachmentId != null;
    }
}
