// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.TextRule;
import org.springframework.data.annotation.Id;
import org.springframework.data.relational.core.mapping.Table;

/**
 * The public key of a client PC account (Ed25519, X.509 DER in standard base64) that the owner registered under a label,
 * and when. The hook of that account signs the attestation of every write with the private half, so the key stands for a
 * host and no author is bound to it: any session of that host is proven by it, and what a session may do is decided by
 * its grants. Keys are never deleted: revoking a key closes its row. {@code labelKey} and {@code fingerprintKey} are
 * never-null keys under plain UNIQUE constraints: the label and the fingerprint while the key is live,
 * {@code revoked:<id>} once it is closed, so at most one live key has a label, one key is live under one label only, and
 * any number of closed rows may coexist.
 *
 * <p>The record holds no secret: a public key and its fingerprint are what the owner sees and compares.
 */
@Table("host_key")
public record HostKey(@Id Long id, String label, String publicKey, String fingerprint, String registeredBy,
        Instant registeredAt, @Nullable Instant revokedAt, @Nullable String note, String labelKey,
        String fingerprintKey) implements SelfConsistent {

    /** The longest label ({@code host_key.label} is 100 characters). */
    public static final int LABEL_MAX = 100;

    /** The label of a host key as the owner gives it: a letter or digit first, then letters, digits, dot, underscore, hyphen. */
    public static final String LABEL_FORMAT = "[A-Za-z0-9][A-Za-z0-9._-]{0," + (LABEL_MAX - 1) + "}";

    private static final Pattern LABEL_PATTERN = Pattern.compile(LABEL_FORMAT);
    private static final Pattern FINGERPRINT_PATTERN = Pattern.compile("[0-9a-f]{64}");

    @Override
    public List<ValidationIssue> inconsistencies() {
        return new Inconsistencies()
                .when(revokedAt != null && revokedAt.isBefore(registeredAt), "revoked_at",
                        ValidationReason.MUST_NOT_BE_BEFORE, "registered_at")
                .list();
    }

    /**
     * Whether the text can be the label of a host key. A label that looks like a fingerprint (64 hex characters) is not
     * one, so that the owner's command that names a key by its fingerprint or its label never has to guess which it was
     * given.
     */
    public static boolean isLabel(@Nullable String text) {
        return text != null && LABEL_PATTERN.matcher(text).matches() && !FINGERPRINT_PATTERN.matcher(text.toLowerCase(java.util.Locale.ROOT)).matches();
    }

    public static String closedKey(long id) {
        return "revoked:" + id;
    }

    /** A new live key. */
    public static HostKey register(long id, String label, String publicKey, String fingerprint, String registeredBy,
            Instant now, @Nullable String note) {
        return new HostKey(id, label, publicKey, fingerprint, registeredBy, now, null,
                TextRule.GRANT_NOTE.optional(note), label, fingerprint);
    }
}
