// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * {@code <PROJECT_CODE>-TR-<number>}: the id of a run of test cases, issued by the server from the counter of its
 * project, zero-padded to at least 4 digits.
 */
public record TestRunId(String value) {

    public static final Pattern FORMAT = Pattern.compile("([A-Z][A-Z0-9_]{0,31})-TR-([0-9]{4," + IssueId.MAX_DIGITS + "})");

    public TestRunId(@Nullable String value) {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw malformed();
        }
        this.value = value;
    }

    public static ValidationException malformed() {
        return ValidationException.invalid("run_id", ValidationReason.TEST_ID_FORMAT, "<PROJECT_CODE>-TR-<number>");
    }

    public static TestRunId of(@Nullable String value) {
        return new TestRunId(value);
    }

    public static TestRunId of(ProjectCode code, long number) {
        String digits = Long.toString(number);
        return new TestRunId(code.value() + "-TR-" + "0".repeat(Math.max(0, 4 - digits.length())) + digits);
    }

    /** The project code that the id starts with. */
    public String projectCode() {
        return value.substring(0, value.indexOf("-TR-"));
    }
}
