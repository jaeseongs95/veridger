// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.error;

/** Error tokens of category ADMIN. */
public enum AdminCode implements ErrorCode {
    AGENT_TOKEN_FORBIDDEN("error.AGENT_TOKEN_FORBIDDEN"),
    UNAUTHORIZED("error.UNAUTHORIZED"),
    DNS_REBINDING_BLOCKED("error.DNS_REBINDING_BLOCKED"),
    TOO_MANY_AUTH_FAILURES("error.TOO_MANY_AUTH_FAILURES"),
    COMMON_CODE_DELETE_FORBIDDEN("error.COMMON_CODE_DELETE_FORBIDDEN"),
    PAYLOAD_TOO_LARGE("error.PAYLOAD_TOO_LARGE"),
    CSRF_REJECTED("error.CSRF_REJECTED"),
    /** An owner write arrived without the passkey assertion that approves it. */
    PASSKEY_APPROVAL_REQUIRED("error.PASSKEY_APPROVAL_REQUIRED"),
    /** The approval is for another action, another session, was used already, has expired or does not verify. */
    PASSKEY_APPROVAL_INVALID("error.PASSKEY_APPROVAL_INVALID"),
    /** No live passkey exists, so nothing can be approved or signed in yet. */
    PASSKEY_NONE_REGISTERED("error.PASSKEY_NONE_REGISTERED"),
    /** The one-time registration code is missing, unknown, expired or used. */
    PASSKEY_CODE_INVALID("error.PASSKEY_CODE_INVALID"),
    /** The relying party id or the origin of the assertion is not the one of this admin web. */
    PASSKEY_HOST_MISMATCH("error.PASSKEY_HOST_MISMATCH"),
    /** A passkey needs HTTPS (loopback excepted). */
    PASSKEY_HTTPS_REQUIRED("error.PASSKEY_HTTPS_REQUIRED"),
    /** The assertion does not verify (signature, challenge, type, user verification, unknown credential). */
    PASSKEY_ASSERTION_INVALID("error.PASSKEY_ASSERTION_INVALID"),
    /** The last live passkey cannot be closed in the admin web (reset it from the owner's shell instead). */
    PASSKEY_LAST_KEY("error.PASSKEY_LAST_KEY"),
    /** A passkey is live already: only one passkey is registered, so neither a second one nor a code for it is accepted. */
    PASSKEY_ALREADY_REGISTERED("error.PASSKEY_ALREADY_REGISTERED"),
    /**
     * A sensitive action requires fresh re-authentication by the active sign-in method: one re-authentication allows one
     * sensitive action.
     */
    REAUTH_REQUIRED("error.REAUTH_REQUIRED");

    private final String messageKey;

    AdminCode(String messageKey) {
        this.messageKey = messageKey;
    }

    @Override
    public ErrorCategory category() {
        return ErrorCategory.ADMIN;
    }

    @Override
    public String messageKey() {
        return messageKey;
    }
}
