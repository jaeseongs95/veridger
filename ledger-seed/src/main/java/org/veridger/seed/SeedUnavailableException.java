// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import java.io.Serial;

/** The seed bundle cannot be built or read (a bad source file, a missing or damaged bundle); the message says which and why. */
public final class SeedUnavailableException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public SeedUnavailableException(String message) {
        super(message);
    }

    public SeedUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
