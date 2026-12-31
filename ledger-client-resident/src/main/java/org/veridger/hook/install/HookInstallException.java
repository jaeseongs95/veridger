// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import org.jspecify.annotations.Nullable;
import java.io.Serial;

/** Signals a rejected option, invalid host configuration, failed resident start, or failed smoke check during install. */
public final class HookInstallException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** {@code cause} is what failed underneath, {@code null} when the installer itself refuses. */
    public HookInstallException(String message, @Nullable Throwable cause) {
        super(message, cause);
    }
}
