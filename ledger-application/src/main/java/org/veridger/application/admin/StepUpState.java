// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.AdminCode;
import org.veridger.domain.error.AdminException;

/**
 * Step-up re-authentication of the current owner session, as one sensitive action sees it. {@code verified} and
 * {@code verifiedAt} describe the session when the request started (for the page); {@link #requireAndConsume()} is the
 * one gate of every sensitive action: it spends the session's proof, so one re-authentication authorizes exactly one
 * sensitive action. The proof is bound to the owner's active sign-in method ({@code passkey}, {@code token}, or
 * {@code oidc}) and is valid for a short window only. A request that carries the credential of the sign-in itself is its own
 * proof, for one action as well.
 */
public record StepUpState(boolean verified, String signInMethod, @Nullable Instant verifiedAt, Proof proof) {

    public static final String METHOD_PASSKEY = "passkey";
    public static final String METHOD_TOKEN = "token";
    public static final String METHOD_OIDC = "oidc";
    public static final String METHOD_UNKNOWN = "unknown";

    /** The session's proof of a step-up re-authentication. */
    @FunctionalInterface
    public interface Proof {

        /**
         * Removes a fresh proof of the session atomically and answers whether there was one; a second call, or a call from
         * another request of the same session, answers {@code false}.
         */
        boolean spend();
    }

    private static final Proof NONE = () -> false;

    public StepUpState(boolean verified, @Nullable String signInMethod, @Nullable Instant verifiedAt, Proof proof) {
        this.verified = verified;
        this.signInMethod = signInMethod == null ? METHOD_UNKNOWN : signInMethod;
        this.verifiedAt = verifiedAt;
        this.proof = proof;
    }

    /** A session that has no proof and cannot get one in this request (no request, no owner, unknown sign-in method). */
    public static StepUpState unverified(@Nullable String signInMethod) {
        return new StepUpState(false, signInMethod, null, NONE);
    }

    /** A session that held a fresh proof verified at {@code verifiedAt} when the request started. */
    public static StepUpState verified(@Nullable String signInMethod, Instant verifiedAt, Proof proof) {
        return new StepUpState(true, signInMethod, verifiedAt, proof);
    }

    /**
     * Spends the session's proof for one sensitive action, or throws {@link AdminCode#REAUTH_REQUIRED} when the session
     * has no fresh proof (never re-authenticated, expired, or already spent by another sensitive action).
     */
    public void requireAndConsume() {
        if (!proof.spend()) {
            throw new AdminException(AdminCode.REAUTH_REQUIRED, List.of());
        }
    }
}
