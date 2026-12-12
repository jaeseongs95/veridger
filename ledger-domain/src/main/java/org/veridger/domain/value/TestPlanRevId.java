// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.regex.Pattern;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * {@code <PROJECT_CODE>-TP-<number>}: the id of a revision of the plan of test cases of a milestone, issued by the server from the counter of its
 * project, zero-padded to at least 4 digits.
 */
public record TestPlanRevId(String value) {

    public static final Pattern FORMAT = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-TP-([0-9]{4," + IssueId.MAX_DIGITS + "})");

    public TestPlanRevId {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw malformed();
        }
    }

    public static ValidationException malformed() {
        return ValidationException.invalid("rev_id", ValidationReason.TEST_ID_FORMAT, "<PROJECT_CODE>-TP-<number>");
    }

    public static TestPlanRevId of(String value) {
        return new TestPlanRevId(value);
    }

    public static TestPlanRevId of(ProjectCode code, long number) {
        String digits = Long.toString(number);
        return new TestPlanRevId(code.value() + "-TP-" + "0".repeat(Math.max(0, 4 - digits.length())) + digits);
    }

    /** The project code that the id starts with. */
    public String projectCode() {
        return value.substring(0, value.indexOf("-TP-"));
    }
}
