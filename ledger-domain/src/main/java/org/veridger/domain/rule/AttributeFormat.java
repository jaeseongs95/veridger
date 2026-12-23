// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.value.Token;
import org.veridger.domain.value.VisibleText;

/**
 * The format of an attribute value that a program reads: a common code slot ({@code atrb01}–{@code atrb10}) that a code group
 * declares, or a project attribute. {@code FLAG} is {@code Y} or {@code N}, {@code INTEGER} a whole number, {@code DATE} a calendar
 * date {@code YYYY-MM-DD}, {@code TEXT} any text. {@code CODE} is a project attribute whose values are codes of a common code
 * group; it has no textual check of its own (the code catalog decides).
 */
public enum AttributeFormat implements Token {
    FLAG,
    INTEGER,
    TEXT,
    DATE,
    CODE;

    /** The value of a flag that is on. */
    public static final String YES = "Y";
    /** The value of a flag that is off. */
    public static final String NO = "N";

    @Override
    public String token() {
        return name();
    }

    /**
     * The value as it is stored: a flag in upper case, a whole number without leading zeros or sign {@code +}, a date as
     * ISO {@code YYYY-MM-DD}, a text as given. {@code null} stays {@code null}.
     *
     * @param field the wire name of the value, for the failure
     * @throws ValidationException VALIDATION_FAILED when the value does not have the format
     */
    public @Nullable String normalize(String field, @Nullable String value) {
        if (value == null) {
            return null;
        }
        return switch (this) {
            case FLAG -> {
                String flag = VisibleText.token(value).toUpperCase(Locale.ROOT);
                if (!YES.equals(flag) && !NO.equals(flag)) {
                    throw ValidationException.invalid(field, ValidationReason.MUST_BE_EXACTLY_ONE_OF, YES, NO);
                }
                yield flag;
            }
            case INTEGER -> {
                try {
                    yield Long.toString(Long.parseLong(VisibleText.token(value)));
                } catch (NumberFormatException e) {
                    throw ValidationException.invalid(field, ValidationReason.NOT_AN_INTEGER, e);
                }
            }
            case DATE -> {
                try {
                    yield java.time.LocalDate.parse(VisibleText.token(value)).toString();
                } catch (java.time.format.DateTimeParseException e) {
                    throw ValidationException.invalid(field, ValidationReason.NOT_A_DATE, e);
                }
            }
            case TEXT, CODE -> value;
        };
    }
}
