// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.Optional;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * The id of a purpose of a project: the project code, {@code -P-} and a number of at least four digits
 * ({@code <PROJECT_CODE>-P-NNNN}). Only the server issues it; the number orders the purposes of a project.
 */
public record PurposeId(String value) {

    /** What stands between the project code and the number; a project code holds no hyphen. */
    private static final String SEPARATOR = "-P-";

    /** The one form of the id; the number has 4 to 18 digits so that it always fits a {@code long}. */
    public static final Pattern FORMAT = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-P-([0-9]{4," + IssueId.MAX_DIGITS + "})");

    public PurposeId(@Nullable String value) {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw ValidationException.invalid("id", ValidationReason.PURPOSE_ID_FORMAT);
        }
        this.value = value;
    }

    /** The id of a text, or empty when the text is not a purpose id; nothing is thrown. */
    public static Optional<PurposeId> parse(@Nullable String value) {
        return value != null && FORMAT.matcher(value).matches() ? Optional.of(new PurposeId(value)) : Optional.empty();
    }

    public static PurposeId of(@Nullable String value) {
        return new PurposeId(value);
    }

    /** The id the server issues for purpose number {@code number} of a project. */
    public static PurposeId of(ProjectCode code, long number) {
        return new PurposeId(code.value() + SEPARATOR + IssueId.zeroPadded(number));
    }
}
