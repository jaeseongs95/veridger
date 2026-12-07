// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.regex.Pattern;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * {@code <PROJECT_CODE>-VER-<number>}: the id of a verification record, issued by the server from the counter of its project,
 * zero-padded to at least 4 digits like the other ids.
 */
public record VerificationId(String value) {

    public static final Pattern FORMAT = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-VER-([0-9]{4," + IssueId.MAX_DIGITS + "})");

    public VerificationId {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw malformed();
        }
    }

    public static ValidationException malformed() {
        return ValidationException.invalid("verification_id", ValidationReason.VERIFICATION_ID_FORMAT);
    }

    public static VerificationId of(String value) {
        return new VerificationId(value);
    }

    public static VerificationId of(ProjectCode code, long number) {
        return new VerificationId(code.value() + "-VER-" + IssueId.zeroPadded(number));
    }
}
