// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.secret;

import java.util.Objects;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.commandline.FailureException;
import org.veridger.servertool.ServerErrorCode;

/**
 * A validated secret name; it becomes a file name, so path separators and a leading dot are impossible. A missing name is
 * refused like any other wrong one, so the name of an instance is always there.
 */
public record SecretName(@Nullable String value) {

    private static final Pattern ALLOWED = Pattern.compile("^[a-z][a-z0-9._-]{0,63}$");

    public SecretName {
        // The refusal carries no argument: the rejected text is never echoed.
        if (value == null || !ALLOWED.matcher(value).matches()) {
            throw new FailureException(ServerErrorCode.INVALID_SECRET_NAME);
        }
    }

    @Override
    public String value() {
        return Objects.requireNonNull(value);
    }
}
