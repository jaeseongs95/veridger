// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * The id of an architecture decision record: the project code, {@code -ADR-} and a number of at least four digits
 * ({@code <PROJECT_CODE>-ADR-NNNN}). Only the server issues it; the number orders the records of a project.
 */
public record AdrId(String value) {

    /** What stands between the project code and the number; a project code holds no hyphen. */
    private static final String SEPARATOR = "-ADR-";

    /** The one form of the id; the number has 4 to 18 digits so that it always fits a {@code long}. */
    public static final Pattern FORMAT = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-ADR-([0-9]{4," + IssueId.MAX_DIGITS + "})");

    public AdrId(@Nullable String value) {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw malformed();
        }
        this.value = value;
    }

    /** The id of a text, or empty when the text is not an ADR id; nothing is thrown. */
    public static Optional<AdrId> parse(@Nullable String value) {
        return value != null && FORMAT.matcher(value).matches() ? Optional.of(new AdrId(value)) : Optional.empty();
    }

    /** The failure of a text that is not an ADR id. */
    public static ValidationException malformed() {
        return ValidationException.invalid("adr_id", ValidationReason.ADR_ID_FORMAT);
    }

    public static AdrId of(@Nullable String value) {
        return new AdrId(value);
    }

    /** The id the server issues for record number {@code number} of a project. */
    public static AdrId of(ProjectCode code, long number) {
        return new AdrId(code.value() + SEPARATOR + IssueId.zeroPadded(number));
    }

    public ProjectCode projectCode() {
        return new ProjectCode(value.substring(0, value.indexOf(SEPARATOR)));
    }

    public long number() {
        return Long.parseLong(value.substring(value.indexOf(SEPARATOR) + SEPARATOR.length()));
    }
}
