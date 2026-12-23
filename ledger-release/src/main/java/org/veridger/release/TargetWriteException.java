// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.release;

import java.io.IOException;
import java.io.Serial;

/** Raised when creating, writing, finishing, or moving a downloaded release asset to its local target fails. */
public final class TargetWriteException extends IOException {

    @Serial
    private static final long serialVersionUID = 1L;

    public TargetWriteException(String message, IOException cause) {
        super(message, cause);
    }
}
