// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/**
 * Why a write was made: 10..1000 characters after trimming (characters, not bytes). Stored trimmed, in Unicode NFC with LF line
 * ends, and under the one policy of human-entered text ({@link VisibleText}): no control, format (bidirectional), unassigned or
 * private-use character, and invisible characters do not count towards the length.
 */
public record Reason(String text) {

    public static final int MIN = 10;
    public static final int MAX = 1000;

    public Reason(@Nullable String text) {
        this.text = validated(text);
    }

    public static Reason of(@Nullable String text) {
        return new Reason(text);
    }

    /**
     * The reason trimmed, when its length is within {@link #MIN}..{@link #MAX} characters: the one place that knows
     * the bounds, for the value and for a stored history entry alike.
     *
     * @throws ValidationException REASON_INVALID when the text is missing, too short or too long, or holds a character a reason
     *         may not hold
     */
    public static String validated(@Nullable String text) {
        return validated("reason", text);
    }

    /**
     * As {@link #validated(String)} for a reason given as {@code field}: the failure of the field {@code reason} is
     * REASON_INVALID, that of another field (a waiver reason) VALIDATION_FAILED.
     */
    public static String validated(String field, @Nullable String text) {
        String value = text == null ? "" : VisibleText.normalize(text, true);
        int bad = VisibleText.firstDisallowed(value, true);
        if (bad >= 0) {
            throw invalid(field, ValidationReason.CONTAINS_CONTROL_CHAR, VisibleText.codePointName(bad));
        }
        String trimmed = VisibleText.stripEdges(value);
        int length = VisibleText.hasVisibleGlyph(trimmed) ? trimmed.codePointCount(0, trimmed.length()) : 0;
        if (length < MIN || length > MAX) {
            throw invalid(field, ValidationReason.MUST_BE_CHARS_RANGE, String.valueOf(MIN), String.valueOf(MAX));
        }
        return trimmed;
    }

    private static ValidationException invalid(String field, ValidationReason reason, String... reasonArgs) {
        if (!"reason".equals(field)) {
            return ValidationException.invalid(field, reason, reasonArgs);
        }
        return new ValidationException(ValidationCode.REASON_INVALID, List.of(),
                List.of(new ValidationIssue(field, reason, List.of(reasonArgs))), Map.of());
    }
}
