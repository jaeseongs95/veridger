// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.text.Normalizer;
import java.util.List;
import java.util.Objects;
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
    public static final int MAX_STEPS = 4000;
    public static final int MAX_EXPECTED_RESULT = 2000;
    public static final int MAX_FRAMEWORK = 32;
    public static final int MAX_PATH = 1000;
    /** The most characters of the tags of a case, joined with commas. */
    public static final int MAX_TAGS = 1000;
    /** The most tags of a case. */
    public static final int MAX_TAG_COUNT = 100;

    /** Prefix for synthetic unique {@code test_ref_key} values of manual test cases without a {@code test_ref}. */
    public static final String MANUAL_REF_KEY_PREFIX = "manual:";

    /** Uppercase-only code pattern enforced for {@code TEST_CASE_KIND} so IDs stay strictly canonical. */
    public static final Pattern KIND_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    private TestCaseText() {
    }

    /** Validates a required uppercase {@code TEST_CASE_KIND} code. */
    public static String requiredKindCode(@Nullable String raw, String field) {
        if (raw == null) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            throw ValidationException.invalid(field, ValidationReason.MUST_NOT_BE_BLANK);
        }
        if (!KIND_CODE_PATTERN.matcher(trimmed).matches()) {
            throw ValidationException.invalid(field, ValidationReason.TEST_CASE_KIND_FORMAT);
        }
        return trimmed;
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
     * The tags of a case as they are stored, or {@code null} when none is given: at most {@value #MAX_TAG_COUNT} tags, each the
     * text of a key ({@link TestCaseKey#check}: NFC, no control character, not blank, no ledger id) without a comma, sorted and
     * unique, joined with commas in at most {@value #MAX_TAGS} characters (code points). The one rule of a save, a sync and a
     * manifest file.
     *
     * @param path the field of the tags, for the errors ({@code path[i]} names one tag)
     */
    public static @Nullable String tags(String path, @Nullable List<@Nullable String> input) {
        if (input == null || input.isEmpty()) {
            return null;
        }
        if (input.size() > MAX_TAG_COUNT) {
            throw ValidationException.invalid(path, ValidationReason.MUST_HOLD_ITEMS, "0", Integer.toString(MAX_TAG_COUNT));
        }
        TreeSet<String> tags = new TreeSet<>();
        for (int i = 0; i < input.size(); i++) {
            String tag = TestCaseKey.check(input.get(i), path + "[" + i + "]");
            if (tag.indexOf(',') >= 0) {
                throw ValidationException.invalid(path + "[" + i + "]", ValidationReason.MUST_MATCH, "[^,]+");
            }
            tags.add(tag);
        }
        String joined = String.join(",", tags);
        if (joined.codePointCount(0, joined.length()) > MAX_TAGS) {
            throw ValidationException.invalid(path, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(MAX_TAGS));
        }
        return joined;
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
     * (replacing line breaks/tabs with single spaces and stripping disallowed control characters).
     */
    public static String clipTitle(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String normalized = Normalizer.normalize(raw.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ')
                .replace('\t', ' '), Normalizer.Form.NFC);
        StringBuilder out = new StringBuilder(Math.min(normalized.length(), MAX_TITLE));
        int count = 0;
        for (int i = 0; i < normalized.length() && count < MAX_TITLE; ) {
            int cp = normalized.codePointAt(i);
            if (!isDisallowedSingleLine(cp)) {
                out.appendCodePoint(cp);
                count++;
            }
            i += Character.charCount(cp);
        }
        String clipped = VisibleText.stripEdges(out.toString());
        return VisibleText.hasVisibleGlyph(clipped) ? clipped : "";
    }

    /**
     * Sanitizes pre-v17 text into a valid multi-line purpose of at most {@value #MAX_PURPOSE} code points
     * (normalizing line endings and stripping disallowed control/bidi characters).
     */
    public static String clipPurpose(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        String normalized = Normalizer.normalize(raw.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC);
        StringBuilder out = new StringBuilder(Math.min(normalized.length(), MAX_PURPOSE));
        int count = 0;
        for (int i = 0; i < normalized.length() && count < MAX_PURPOSE; ) {
            int cp = normalized.codePointAt(i);
            if (!isDisallowedMultiLine(cp)) {
                out.appendCodePoint(cp);
                count++;
            }
            i += Character.charCount(cp);
        }
        String clipped = VisibleText.stripEdges(out.toString());
        return VisibleText.hasVisibleGlyph(clipped) ? clipped : "";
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

    static boolean isDisallowedSingleLine(int cp) {
        return VisibleText.isDisallowedSingleLine(cp);
    }

    static boolean isDisallowedMultiLine(int cp) {
        return VisibleText.isDisallowedMultiLine(cp);
    }
}
