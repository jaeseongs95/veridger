// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.reauth;

import java.io.Serial;
import org.springframework.security.core.AuthenticationException;

/**
 * The provider answered a step-up with a sign-in that is not the re-authentication of the owner. Thrown while the callback
 * is still being authenticated, so nothing of that sign-in is stored: the session of the browser stays as it was.
 */
final class StepUpRefusedException extends AuthenticationException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final StepUpRefusal refusal;
    private final String returnTo;

    StepUpRefusedException(StepUpRefusal refusal, String returnTo) {
        super("the step-up re-authentication was refused: " + refusal);
        this.refusal = refusal;
        this.returnTo = returnTo;
    }

    StepUpRefusal refusal() {
        return refusal;
    }

    /** The page the step-up was started from. */
    String returnTo() {
        return returnTo;
    }
}
