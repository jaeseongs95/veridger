// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import org.jspecify.annotations.Nullable;
import java.io.Serial;
import lombok.Getter;

/** The refusal of a call of an agent that this program carries out itself: a code, and the message that the agent reads. */
@Getter
public final class CallRefusedException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    private final String code;

    /** {@code cause} is what failed underneath, {@code null} when the call itself is what is refused. */
    public CallRefusedException(String code, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.code = code;
    }
}
