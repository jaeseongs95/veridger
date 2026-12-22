// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.util.List;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestCasePriority;

/**
 * Normalization and validation rules for standard QA test case fields ({@code kind_code}, {@code title},
 * {@code purpose}, {@code preconditions}, {@code steps}, {@code expected_result}, {@code priority},
 * {@code test_ref_key}) introduced in v17.0.0.
 *
 * <p>Human-authored QA prose ({@code title}, {@code purpose}, {@code preconditions}, {@code steps},
 * {@code expected_result}) preserves ledger record IDs so test cases can trace back to specs, issues, and tasks,
 * and follows the one policy of human-entered text ({@link VisibleText#text}): control and bidirectional formatting characters
 * are refused with {@link ValidationReason#CONTAINS_CONTROL_CHAR} before the edges are stripped.
 */
public final class TestCaseText {

    public static final int MAX_TITLE = 300;
    public static final int MAX_PURPOSE = 2000;
    public static final int MAX_PRECONDITIONS = 2000;
    /** The width of the column {@code test_case.inputs}. */
    public static final int MAX_INPUTS = 4000;
    public static final int MAX_STEPS = 4000;
    public static final int MAX_EXPECTED_RESULT = 2000;
    /** The width of the column {@code test_case.postconditions}. */
    public static final int MAX_POSTCONDITIONS = 2000;
    /** The width of the column {@code test_case.environment}. */
    public static final int MAX_ENVIRONMENT = 1000;
    public static final int MAX_FRAMEWORK = 32;
    public static final int MAX_PATH = 1000;
    /** The width of the column {@code test_tag.name}. */
    public static final int MAX_TAG_NAME = 200;

    /** Prefix for synthetic unique {@code test_ref_key} values of manual test cases without a {@code test_ref}. */
    public static final String MANUAL_REF_KEY_PREFIX = "manual:";

    /** Uppercase-only code pattern of {@code TEST_CASE_KIND}, so IDs stay strictly canonical, and of the tags of test cases. */
    public static final Pattern KIND_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    private TestCaseText() {
    }

    /**
     * Validates a required uppercase {@code TEST_CASE_KIND} code under the one policy of human-entered text
     * ({@link VisibleText#text}): a control or format character is refused as one, also at an edge.
     */
    public static String requiredKindCode(@Nullable String raw, String field) {
        if (raw == null) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        String code = VisibleText.text(field, raw, false, true);
        if (code == null) {
            throw ValidationException.invalid(field, ValidationReason.MUST_NOT_BE_BLANK);
        }
        if (!KIND_CODE_PATTERN.matcher(code).matches()) {
            throw ValidationException.invalid(field, ValidationReason.TEST_CASE_KIND_FORMAT);
        }
        return code;
    }

    /** Validates a required single-line title (1..300 code points, NFC, no control/bidi/newline characters). */
    public static String requiredTitle(@Nullable String raw, String field) {
        return Objects.requireNonNull(checkSingleLine(raw, field, MAX_TITLE, true));
    }

    /** Validates a required multi-line purpose (1..2000 code points, LF/NFC, no disallowed control/bidi chars). */
    public static String requiredPurpose(@Nullable String raw, String field) {
        return Objects.requireNonNull(checkMultiLine(raw, field, MAX_PURPOSE, true));
    }

    /** Validates an optional multi-line QA field ({@code preconditions}, {@code steps}, {@code expected_result}). */
    public static @Nullable String optionalMultiLine(@Nullable String raw, String field, int max) {
        return checkMultiLine(raw, field, max, false);
    }

    /** Validates an optional single-line text field ({@code framework}, {@code source_path}). */
    public static @Nullable String optionalSingleLine(@Nullable String raw, String field, int max) {
        return checkSingleLine(raw, field, max, false);
    }

    /**
     * Parses an optional test case priority: the exact token {@code P1}, {@code P2} or {@code P3} once its invisible edges are
     * stripped, {@code null} when it has no visible glyph. The one rule of a save, a sync, a manifest file and a catalog filter.
     */
    public static @Nullable TestCasePriority optionalPriority(@Nullable String raw, String field) {
        String value = VisibleText.text(field, raw, false, true);
        return value == null ? null : Tokens.parse(field, value, TestCasePriority.values());
    }

    /**
     * The code of a tag that is made now: the form of a {@code TEST_CASE_KIND} code, under the one policy of human-entered text
     * ({@link VisibleText#text}).
     */
    public static String requiredTagCode(@Nullable String raw, String field) {
        String code = Objects.requireNonNull(checkSingleLine(raw, field, MAX_TAG_NAME, true));
        if (!KIND_CODE_PATTERN.matcher(code).matches()) {
            throw ValidationException.invalid(field, ValidationReason.MUST_MATCH, KIND_CODE_PATTERN.pattern());
        }
        return code;
    }

    /**
     * The name of a tag: one line without a comma, as the history of a case joins the names of its tags with commas.
     */
    public static String requiredTagName(@Nullable String raw, String field) {
        String name = Objects.requireNonNull(checkSingleLine(raw, field, MAX_TAG_NAME, true));
        if (name.indexOf(',') >= 0) {
            throw ValidationException.invalid(field, ValidationReason.MUST_MATCH, "[^,]+");
        }
        return name;
    }

    /**
     * The codes of the tags that a caller names, sorted and unique: {@code null} when the caller gives none (a case keeps the tags
     * it has), an empty set when the caller gives an empty list (a case loses its tags). A blank text and one with a control
     * character are refused here; whether the project has a tag of the code is for the caller to look up.
     *
     * @param path the field of the tags, for the errors ({@code path[i]} names one tag)
     */
    public static @Nullable SortedSet<String> tagCodes(String path, @Nullable List<@Nullable String> input) {
        if (input == null) {
            return null;
        }
        SortedSet<String> codes = new TreeSet<>();
        for (int i = 0; i < input.size(); i++) {
            codes.add(tagCode(input.get(i), path + "[" + i + "]"));
        }
        return codes;
    }

    /** The code of one tag that a caller names, read as {@link #tagCodes} reads each. */
    public static String tagCode(@Nullable String raw, String field) {
        return Objects.requireNonNull(checkSingleLine(raw, field, MAX_TAG_NAME, true));
    }

    /** Validates an optional automated runner reference ({@code test_ref}); blank returns {@code null}. */
    public static @Nullable TestCaseKey optionalTestRef(@Nullable String raw, String field) {
        if (!VisibleText.hasVisibleGlyph(raw)) {
            return null;
        }
        return TestCaseKey.of(raw, field);
    }

    /** Synthetic unique {@code test_ref_key} for a manual case whose {@code test_ref} is {@code null}. */
    public static String manualRefKey(String caseId) {
        return MANUAL_REF_KEY_PREFIX + caseId;
    }

    /** Portable NOT NULL {@code test_ref_key}: the SHA-256 hash when {@code test_ref} is present, else {@link #manualRefKey}. */
    public static String refKey(String caseId, @Nullable String testRefHash) {
        return testRefHash != null ? testRefHash : manualRefKey(caseId);
    }

    /**
     * Produces a valid single-line title of at most {@value #MAX_TITLE} code points from arbitrary pre-v17 text
     * ({@link VisibleText#clipped}; a line break of either form becomes one space); empty when nothing visible is left.
     */
    public static String clipTitle(@Nullable String raw) {
        String oneBreak = raw == null ? null : raw.replace("\r\n", "\n");
        return Objects.requireNonNullElse(VisibleText.clipped(oneBreak, false, MAX_TITLE), "");
    }

    /**
     * Sanitizes pre-v17 text into a valid multi-line purpose of at most {@value #MAX_PURPOSE} code points
     * ({@link VisibleText#clipped}); empty when nothing visible is left.
     */
    public static String clipPurpose(@Nullable String raw) {
        return Objects.requireNonNullElse(VisibleText.clipped(raw, true, MAX_PURPOSE), "");
    }

    private static @Nullable String checkSingleLine(@Nullable String raw, String field, int max, boolean required) {
        return check(raw, field, max, required, false);
    }

    private static @Nullable String checkMultiLine(@Nullable String raw, String field, int max, boolean required) {
        return check(raw, field, max, required, true);
    }

    private static @Nullable String check(@Nullable String raw, String field, int max, boolean required,
            boolean multiLine) {
        if (raw == null) {
            if (required) {
                throw ValidationException.invalid(field, ValidationReason.REQUIRED);
            }
            return null;
        }
        String text = VisibleText.text(field, raw, multiLine, true, max);
        if (text == null && required) {
            throw ValidationException.invalid(field, ValidationReason.MUST_NOT_BE_BLANK);
        }
        return text;
    }
}
