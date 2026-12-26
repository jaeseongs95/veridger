// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;

/**
 * What a failed start says: the message of every cause, and for a failed validation of bound properties the message of
 * each violated constraint (the binder's exception carries them in its errors, not in its own message).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class FailureText {

    /** The text of {@code failure}; empty when there is none (a start that did not fail). */
    public static String of(@Nullable Throwable failure) {
        StringBuilder shown = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            shown.append(cause.getMessage()).append('\n');
            if (cause instanceof BindValidationException validation) {
                validation.getValidationErrors().getAllErrors()
                        .forEach(error -> shown.append(error.getDefaultMessage()).append('\n'));
            }
        }
        return shown.toString();
    }
}
