// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import java.io.Serial;

/** The seed cannot be read (a missing file, a file that is not UTF-8 text, a bad line); the message says which and why. */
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
