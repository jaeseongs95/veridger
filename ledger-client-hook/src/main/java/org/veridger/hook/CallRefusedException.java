// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import java.io.Serial;
import lombok.Getter;

/** The refusal of a call of an agent that this program carries out itself: a code, and the message that the agent reads. */
@Getter
public final class CallRefusedException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String code;

    public CallRefusedException(String code, String message) {
        super(message);
        this.code = code;
    }

    public CallRefusedException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }
}
