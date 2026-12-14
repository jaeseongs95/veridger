// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.regex.Pattern;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * {@code <PROJECT_CODE>-TC-<number>}: the id of a test case of a project, issued by the server from the counter of its
 * project, zero-padded to at least 6 digits.
 */
public record TestCaseId(String value) {

    public static final Pattern FORMAT = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-TC-([0-9]{6," + IssueId.MAX_DIGITS + "})");

    public TestCaseId {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw malformed();
        }
    }

    public static ValidationException malformed() {
        return ValidationException.invalid("case_id", ValidationReason.TEST_ID_FORMAT, "<PROJECT_CODE>-TC-<number>");
    }

    public static TestCaseId of(String value) {
        return new TestCaseId(value);
    }

    public static TestCaseId of(ProjectCode code, long number) {
        String digits = Long.toString(number);
        return new TestCaseId(code.value() + "-TC-" + "0".repeat(Math.max(0, 6 - digits.length())) + digits);
    }

    /** The project code that the id starts with. */
    public String projectCode() {
        return value.substring(0, value.indexOf("-TC-"));
    }
}
