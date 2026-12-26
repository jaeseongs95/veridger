// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/** The whole numbers that a form sends as text, such as the version of the record it was opened with. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class WholeNumber {

    /**
     * The number of a field that must have one.
     *
     * @throws ValidationException REQUIRED when the field is empty, NOT_AN_INTEGER when its text is no whole number
     */
    public static long required(String field, @Nullable String raw) {
        String text = VisibleText.token(raw);
        if (text.isEmpty()) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException bad) {
            throw ValidationException.invalid(field, ValidationReason.NOT_AN_INTEGER, bad);
        }
    }
}
