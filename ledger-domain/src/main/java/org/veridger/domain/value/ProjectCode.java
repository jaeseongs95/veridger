// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** Short upper-case project code that forms the prefix of defect and task ids. */
public record ProjectCode(String value) {

    /** The format the constructor enforces (an import checks it without throwing). */
    public static final Pattern FORMAT = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    public ProjectCode(@Nullable String value) {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw ValidationException.invalid("project_code", ValidationReason.MUST_MATCH, FORMAT.pattern());
        }
        this.value = value;
    }

    public static ProjectCode of(@Nullable String value) {
        return new ProjectCode(value);
    }
}
