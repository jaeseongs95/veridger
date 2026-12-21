// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** A common-code value (category, severity, relation kind): a letter then letters, digits or {@code _}, up to 32. */
public record CodeValue(String value) {

    /** The format the constructor enforces (an import checks it without throwing). */
    public static final Pattern FORMAT = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");

    public CodeValue(@Nullable String value) {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw ValidationException.invalid("code", ValidationReason.MUST_MATCH, FORMAT.pattern());
        }
        this.value = value;
    }

    public static CodeValue of(@Nullable String value) {
        return new CodeValue(value);
    }
}
