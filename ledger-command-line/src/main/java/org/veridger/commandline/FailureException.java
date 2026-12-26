// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline;

import java.io.Serial;
import org.jspecify.annotations.Nullable;

/** The command line is fine but the work was refused or failed (exit code 1). */
public final class FailureException extends CliException {

    @Serial
    private static final long serialVersionUID = 1L;

    public FailureException(ErrorKey code, String... arguments) {
        super(code, null, arguments);
    }

    public FailureException(ErrorKey code, @Nullable Throwable cause, String... arguments) {
        super(code, cause, arguments);
    }
}
