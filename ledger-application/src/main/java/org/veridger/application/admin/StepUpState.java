// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Instant;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Outcome of step-up re-authentication resolved for the current owner session (valid within a short window and bound
 * to the owner's active sign-in method: {@code passkey}, {@code token}, or {@code oidc}).
 */
public record StepUpState(boolean verified, String signInMethod, Instant verifiedAt) {

    public static final String METHOD_PASSKEY = "passkey";
    public static final String METHOD_TOKEN = "token";
    public static final String METHOD_OIDC = "oidc";
    public static final String METHOD_UNKNOWN = "unknown";

    public static StepUpState unverified(String signInMethod) {
        return new StepUpState(false, signInMethod == null ? METHOD_UNKNOWN : signInMethod, null);
    }

    public static StepUpState verified(String signInMethod, Instant verifiedAt) {
        return new StepUpState(true, signInMethod == null ? METHOD_UNKNOWN : signInMethod, verifiedAt);
    }

    /** Throws {@link ValidationReason#REAUTH_REQUIRED} unless fresh step-up verification succeeded for this session. */
    public void requireVerified() {
        if (!verified) {
            throw ValidationException.invalid("reauth", ValidationReason.REAUTH_REQUIRED);
        }
    }
}
