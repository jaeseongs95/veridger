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
 * Why a change was made: at least 10 characters that a reader sees ({@link VisibleText#visibleLength}: a run of invisible
 * characters counts as one gap, a combining mark not at all) and at most 1000 characters in all, after trimming (characters, not
 * bytes). Stored trimmed, in Unicode NFC with LF line ends, and under the one policy of human-entered text ({@link VisibleText}):
 * no control, format (bidirectional), unassigned or private-use character.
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
     * The reason trimmed, when its length is within {@link #MIN}..{@link #MAX} characters.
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
        if (VisibleText.visibleLength(trimmed) < MIN || trimmed.codePointCount(0, trimmed.length()) > MAX) {
            throw invalid(field, ValidationReason.MUST_BE_CHARS_RANGE, String.valueOf(MIN), String.valueOf(MAX));
        }
        return trimmed;
    }

    /**
     * Checks the reason of a history entry, new or stored: {@link #MIN}..{@link #MAX} characters after trimming, whatever they are.
     * A new one is a {@link Reason} already; a stored one may be older than the rule on its characters and stays readable.
     *
     * @throws ValidationException REASON_INVALID when the text is too short or too long
     */
    public static void requireStoredLength(String text) {
        String trimmed = VisibleText.stripEdges(text);
        int length = trimmed.codePointCount(0, trimmed.length());
        if (length < MIN || length > MAX) {
            throw invalid("reason", ValidationReason.MUST_BE_CHARS_RANGE, String.valueOf(MIN), String.valueOf(MAX));
        }
    }

    private static ValidationException invalid(String field, ValidationReason reason, String... reasonArgs) {
        if (!"reason".equals(field)) {
            return ValidationException.invalid(field, reason, reasonArgs);
        }
        return new ValidationException(ValidationCode.REASON_INVALID, List.of(),
                List.of(new ValidationIssue(field, reason, List.of(reasonArgs))), Map.of());
    }
}
