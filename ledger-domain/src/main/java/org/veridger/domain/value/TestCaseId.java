// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * {@code <PROJECT_CODE>-TC-<KIND_CODE>-<number>}: the canonical v17.0.0 id of a test case, issued per
 * {@code (project, TEST_CASE_KIND)} counter and zero-padded to at least 4 digits (for example
 * {@code APP-TC-UNIT-0001}).
 */
public record TestCaseId(String value) {

    /** Canonical v17.0.0 test case id pattern: {@code <PROJECT_CODE>-TC-<KIND_CODE>-<4..18 digits>}. */
    public static final Pattern FORMAT = Pattern.compile(
            "([A-Z][A-Z0-9_]{0,31})-TC-([A-Z][A-Z0-9_]{0,31})-([0-9]{4," + IssueId.MAX_DIGITS + "})");

    /** The form of an id as the messages name it. */
    public static final String FORM = "<PROJECT_CODE>-TC-<KIND_CODE>-<number>";

    /** Pre-v17.0.0 test case id pattern ({@code <PROJECT_CODE>-TC-<6..18 digits>}) for migration & redirects. */
    public static final Pattern PRE_V17_FORMAT = Pattern.compile(
            "([A-Z][A-Z0-9_]{0,31})-TC-([0-9]{6," + IssueId.MAX_DIGITS + "})");

    public TestCaseId(@Nullable String value) {
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw malformed();
        }
        this.value = value;
    }

    public static ValidationException malformed() {
        return ValidationException.invalid("case_id", ValidationReason.TEST_ID_FORMAT, FORM);
    }

    public static TestCaseId of(@Nullable String value) {
        return new TestCaseId(value);
    }

    public static TestCaseId of(ProjectCode code, String kindCode, long number) {
        String checkedKind = TestCaseText.requiredKindCode(kindCode, "kind");
        if (number <= 0) {
            throw new IllegalArgumentException("test case kind sequence must be positive: " + number);
        }
        String digits = Long.toString(number);
        String padded = "0".repeat(Math.max(0, 4 - digits.length())) + digits;
        return new TestCaseId(code.value() + "-TC-" + checkedKind + "-" + padded);
    }

    /** Whether {@code value} matches the canonical v17.0.0 test case id format. */
    public static boolean isValid(@Nullable String value) {
        return value != null && FORMAT.matcher(value).matches();
    }

    /** Whether {@code value} matches the pre-v17.0.0 6-digit test case id format. */
    public static boolean isPreV17Format(@Nullable String value) {
        return value != null && PRE_V17_FORMAT.matcher(value).matches();
    }

    /** The project code that the id starts with. */
    public String projectCode() {
        Matcher m = FORMAT.matcher(value);
        if (!m.matches()) {
            throw malformed();
        }
        return m.group(1);
    }

    /** The {@code TEST_CASE_KIND} code embedded in this id. */
    public String kindCode() {
        Matcher m = FORMAT.matcher(value);
        if (!m.matches()) {
            throw malformed();
        }
        return m.group(2);
    }

    /** The number of the case within its kind. */
    public long number() {
        return Long.parseLong(value.substring(value.lastIndexOf('-') + 1));
    }
}
