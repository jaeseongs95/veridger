// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

/** Error tokens of category TRUST. */
public enum TrustCode implements ErrorCode {
    HOST_ATTESTATION_REQUIRED("error.HOST_ATTESTATION_REQUIRED"),
    AUTHOR_ID_FORMAT("error.AUTHOR_ID_FORMAT"),
    SESSION_NOT_GRANTED("error.SESSION_NOT_GRANTED"),
    VERIFY_NEEDS_REVIEWER_LOGIN("error.VERIFY_NEEDS_REVIEWER_LOGIN"),
    /** The attestation is a bare {@code <vendor>:<session-id>} (the format of the versions 4 to 10, before the host key): nothing proves it. */
    ATTESTATION_UNSIGNED("error.ATTESTATION_UNSIGNED"),
    /**
     * The client that made the call (the hook that signed its attestation) is of another major version than the server, or
     * of a release before the first one that names its version: the two work together only within one major version.
     * {0} = the version of the client ({@code <15.0.0} for a hook before that release), {1} = the major version of the server.
     */
    CLIENT_VERSION_UNSUPPORTED("error.CLIENT_VERSION_UNSUPPORTED"),
    /** The attestation has the prefix of a signed token but is not a canonical token. */
    ATTESTATION_MALFORMED("error.ATTESTATION_MALFORMED"),
    /**
     * The attestation cannot be verified: the signature does not match the claims under the live host key that the
     * token names, or no host key with that id is live on this server. One code for both, with no key id in it: until a
     * signature is proven, a caller must not learn which keys are registered.
     */
    ATTESTATION_SIGNATURE_INVALID("error.ATTESTATION_SIGNATURE_INVALID"),
    /** The token was signed for another tool, operation key or arguments than the call it came with. */
    ATTESTATION_BINDING_MISMATCH("error.ATTESTATION_BINDING_MISMATCH"),
    /** The issue time of the token is further from the server clock than the accepted window. */
    ATTESTATION_TIME_WINDOW("error.ATTESTATION_TIME_WINDOW"),
    /** The CI upload token or OIDC exchange credential is missing, unknown, expired, or revoked. */
    CI_CREDENTIAL_INVALID("error.CI_CREDENTIAL_INVALID"),
    /** The CI credential does not grant access to this project, milestone, or operation. */
    CI_SCOPE_FORBIDDEN("error.CI_SCOPE_FORBIDDEN"),
    /** The OIDC token could not be verified against any active trust policy for the project. */
    CI_OIDC_REJECTED("error.CI_OIDC_REJECTED"),
    /** The OIDC trust policy exceeded its per-minute exchange rate limit. */
    CI_OIDC_RATE_LIMITED("error.CI_OIDC_RATE_LIMITED");

    private final String messageKey;

    TrustCode(String messageKey) {
        this.messageKey = messageKey;
    }

    @Override
    public ErrorCategory category() {
        return ErrorCategory.TRUST;
    }

    @Override
    public String messageKey() {
        return messageKey;
    }
}
