// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Id of an architecture decision record: the project code, {@code -ADR-} and a number of at least four digits
 * ({@code <PROJECT_CODE>-ADR-NNNN}). Only the server issues it; the number orders the records of a project.
 */
public record AdrId(String value) {

    /** The one form of the id; the number has 4 to 18 digits so that it always fits a {@code long}. */
    public static final Pattern FORMAT = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-ADR-([0-9]{4," + IssueId.MAX_DIGITS + "})");

    public AdrId {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw malformed();
        }
    }

    /** The id of a text, or empty when the text is not an ADR id; nothing is thrown. */
    public static Optional<AdrId> parse(String value) {
        return value != null && FORMAT.matcher(value).matches() ? Optional.of(new AdrId(value)) : Optional.empty();
    }

    /** The failure of a text that is not an ADR id. */
    public static ValidationException malformed() {
        return ValidationException.invalid("adr_id", ValidationReason.ADR_ID_FORMAT);
    }

    public static AdrId of(String value) {
        return new AdrId(value);
    }

    /** The id the server issues for record number {@code number} of a project. */
    public static AdrId of(ProjectCode code, long number) {
        return new AdrId(code.value() + "-ADR-" + IssueId.zeroPadded(number));
    }

    public ProjectCode projectCode() {
        return new ProjectCode(matcher().group(1));
    }

    public long number() {
        return Long.parseLong(matcher().group(2));
    }

    private Matcher matcher() {
        Matcher m = FORMAT.matcher(value);
        if (!m.matches()) {
            throw new IllegalStateException("validated in the constructor");
        }
        return m;
    }
}
