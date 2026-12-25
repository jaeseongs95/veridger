// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.commandline.testing;

import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ConfigurableApplicationContext;
import org.veridger.commandline.CliException;
import org.veridger.commandline.ErrorKey;

/**
 * How a command line ended.
 *
 * @param failure what the run threw, or null
 * @param context the application of the run, closed by the time the run returns, or null when the program stays open
 */
public record Outcome(int exitCode, @Nullable RuntimeException failure, @Nullable ConfigurableApplicationContext context) {

    /** The refusal in the failure chain, if the run was refused. */
    public Optional<CliException> refusal() {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof CliException refusal) {
                return Optional.of(refusal);
            }
        }
        return Optional.empty();
    }

    /** The error code of the refusal in the failure chain, if the run was refused. */
    public Optional<ErrorKey> code() {
        return refusal().map(CliException::code);
    }
}
