// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.update;

import java.io.IOException;
import java.io.Serial;

/**
 * A downloaded artifact whose SHA-256 is not the one of the signed {@code SHA256SUMS}. It is an {@link IOException} like the
 * other failures of {@link ChecksumVerifier#verify}, and its own type so that a mismatch is told apart from a file that
 * could not be read.
 */
public final class ChecksumMismatchException extends IOException {

    @Serial
    private static final long serialVersionUID = 1L;

    public ChecksumMismatchException(String message) {
        super(message);
    }
}
