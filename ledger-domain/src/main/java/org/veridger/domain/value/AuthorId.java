// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;

/**
 * A declared author: {@code <client>:<session-id>} (client lower case, 1..32 characters; session 1..128 of
 * {@code [A-Za-z0-9._-]}) or the owner {@code user:owner}. {@code null} means no caller session was resolved.
 */
public record AuthorId(String value) implements ActorId {

    private static final String OWNER_VALUE = "user:owner";

    private static final char SEPARATOR = ':';

    /** The client part of the authors that OAuth connections act as, with its colon. */
    public static final String OAUTH_PREFIX = "oauth:";

    /** The client part of the authors that project CI upload tokens act as, with its colon. */
    public static final String CI_PREFIX = "ci:";

    /** The client part of the authors that CI OIDC exchange credentials act as, with its colon. */
    public static final String CI_OIDC_PREFIX = "ci-oidc:";

    public static final AuthorId OWNER = new AuthorId(OWNER_VALUE);

    private static final Pattern SESSION_FORMAT = Pattern.compile("[a-z][a-z0-9-]{0,31}:[A-Za-z0-9._-]{1,128}");

    public AuthorId(@Nullable String value) {
        if (value == null) {
            throw new TrustException(TrustCode.HOST_ATTESTATION_REQUIRED, List.of());
        }
        if (!matches(value)) {
            throw new TrustException(TrustCode.AUTHOR_ID_FORMAT, List.of(value));
        }
        this.value = value;
    }

    public static AuthorId of(@Nullable String value) {
        return new AuthorId(value);
    }

    /** True for {@code user:owner} and for session authors; {@code user:} is reserved for the owner. */
    public static boolean matches(@Nullable String value) {
        return OWNER_VALUE.equals(value) || isSessionId(value);
    }

    /** True only for {@code <vendor>:<session-id>} session authors; rejects {@code user:owner} and any {@code user:*}. */
    public static boolean isSessionId(@Nullable String value) {
        return value != null && SESSION_FORMAT.matcher(value).matches() && !value.startsWith("user:");
    }

    /**
     * True for the session authors of the client {@code oauth}: the owner gives them to OAuth connections at consent,
     * and only a verified OAuth access token acts as one. A host attestation cannot name them.
     */
    public static boolean isOAuthSessionId(@Nullable String value) {
        return isSessionId(value) && value.startsWith(OAUTH_PREFIX);
    }

    /**
     * True for the session authors reserved for CI upload tokens ({@code ci:<token-id>}) and CI OIDC exchange tokens
     * ({@code ci-oidc:<policy-id>}). Host attestations and OAuth consents cannot claim these namespaces.
     */
    public static boolean isCiSessionId(@Nullable String value) {
        return isSessionId(value) && (value.startsWith(CI_PREFIX) || value.startsWith(CI_OIDC_PREFIX));
    }

    /** The client namespace part before the colon, or {@code user} for the owner. */
    public String client() {
        return value.substring(0, value.indexOf(SEPARATOR));
    }

    /** The part after the colon: the session id of a session author, {@code owner} for the owner. */
    public String session() {
        return value.substring(value.indexOf(SEPARATOR) + 1);
    }
}
