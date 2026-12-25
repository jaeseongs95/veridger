// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.install;

import java.io.Serial;

/** Signals a rejected option, invalid host configuration, failed resident start, or failed smoke check during install. */
public final class HookInstallException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public HookInstallException(String message) {
        super(message);
    }

    public HookInstallException(String message, Throwable cause) {
        super(message, cause);
    }
}
