// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;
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
 * while strictly refusing control and bidirectional formatting characters.
 */
public final class TestCaseText {

    public static final int MAX_TITLE = 300;
    public static final int MAX_PURPOSE = 2000;
    public static final int MAX_PRECONDITIONS = 2000;
    public static final int MAX_STEPS = 4000;
    public static final int MAX_EXPECTED_RESULT = 2000;
    public static final int MAX_FRAMEWORK = 32;
    public static final int MAX_PATH = 1000;
    public static final int MAX_TAGS = 1000;

    /** Prefix for synthetic unique {@code test_ref_key} values of manual test cases without a {@code test_ref}. */
    public static final String MANUAL_REF_KEY_PREFIX = "manual:";

    /** Uppercase-only code pattern enforced for {@code TEST_CASE_KIND} so IDs stay strictly canonical. */
    public static final Pattern KIND_CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    private TestCaseText() {
    }

    /** Validates a required uppercase {@code TEST_CASE_KIND} code. */
    public static String requiredKindCode(String raw, String field) {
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
    public static String requiredTitle(String raw, String field) {
        String text = checkSingleLine(raw, field, MAX_TITLE, true);
        if (text == null) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        return text;
    }

    /** Validates a required multi-line purpose (1..2000 code points, LF/NFC, no disallowed control/bidi chars). */
    public static String requiredPurpose(String raw, String field) {
        String text = checkMultiLine(raw, field, MAX_PURPOSE, true);
        if (text == null) {
            throw ValidationException.invalid(field, ValidationReason.REQUIRED);
        }
        return text;
    }

    /** Validates an optional multi-line QA field ({@code preconditions}, {@code steps}, {@code expected_result}). */
    public static String optionalMultiLine(String raw, String field, int max) {
        return checkMultiLine(raw, field, max, false);
    }

    /** Validates an optional single-line text field ({@code framework}, {@code source_path}). */
    public static String optionalSingleLine(String raw, String field, int max) {
        return checkSingleLine(raw, field, max, false);
    }

    /** Parses an optional test case priority ({@code P1}, {@code P2}, {@code P3}). */
    public static TestCasePriority optionalPriority(String raw, String field) {
        if (raw == null || !VisibleText.hasVisibleGlyph(raw)) {
            return null;
        }
        return Tokens.parse(field, VisibleText.stripEdges(raw).toUpperCase(Locale.ROOT), TestCasePriority.values());
    }

    /** Validates an optional automated runner reference ({@code test_ref}); blank returns {@code null}. */
    public static TestCaseKey optionalTestRef(String raw, String field) {
        if (raw == null || !VisibleText.hasVisibleGlyph(raw)) {
            return null;
        }
        return TestCaseKey.of(raw, field);
    }

    /** Synthetic unique {@code test_ref_key} for a manual case whose {@code test_ref} is {@code null}. */
    public static String manualRefKey(String caseId) {
        return MANUAL_REF_KEY_PREFIX + caseId;
    }

    /** Portable NOT NULL {@code test_ref_key}: the SHA-256 hash when {@code test_ref} is present, else {@link #manualRefKey}. */
    public static String refKey(String caseId, String testRefHash) {
        return testRefHash != null ? testRefHash : manualRefKey(caseId);
    }

    /**
     * Produces a valid single-line title of at most {@value #MAX_TITLE} code points from arbitrary pre-v17 text
     * (replacing line breaks/tabs with single spaces and stripping disallowed control characters).
     */
    public static String clipTitle(String raw) {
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
    public static String clipPurpose(String raw) {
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

    private static String checkSingleLine(String raw, String field, int max, boolean required) {
        if (raw == null) {
            if (required) {
                throw ValidationException.invalid(field, ValidationReason.REQUIRED);
            }
            return null;
        }
        String trimmed = VisibleText.stripEdges(Normalizer.normalize(raw, Normalizer.Form.NFC));
        if (trimmed.isEmpty() || !VisibleText.hasVisibleGlyph(trimmed)) {
            if (required) {
                throw ValidationException.invalid(field, ValidationReason.MUST_NOT_BE_BLANK);
            }
            return null;
        }
        for (int i = 0; i < trimmed.length(); ) {
            int cp = trimmed.codePointAt(i);
            if (isDisallowedSingleLine(cp)) {
                throw ValidationException.invalid(field, ValidationReason.TEST_TEXT_CONTROL,
                        String.format("U+%04X", cp));
            }
            i += Character.charCount(cp);
        }
        if (trimmed.codePointCount(0, trimmed.length()) > max) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(max));
        }
        return trimmed;
    }

    private static String checkMultiLine(String raw, String field, int max, boolean required) {
        if (raw == null) {
            if (required) {
                throw ValidationException.invalid(field, ValidationReason.REQUIRED);
            }
            return null;
        }
        String normalized = VisibleText.stripEdges(
                Normalizer.normalize(raw.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC));
        if (normalized.isEmpty() || !VisibleText.hasVisibleGlyph(normalized)) {
            if (required) {
                throw ValidationException.invalid(field, ValidationReason.MUST_NOT_BE_BLANK);
            }
            return null;
        }
        for (int i = 0; i < normalized.length(); ) {
            int cp = normalized.codePointAt(i);
            if (isDisallowedMultiLine(cp)) {
                throw ValidationException.invalid(field, ValidationReason.TEST_TEXT_CONTROL,
                        String.format("U+%04X", cp));
            }
            i += Character.charCount(cp);
        }
        if (normalized.codePointCount(0, normalized.length()) > max) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(max));
        }
        return normalized;
    }

    static boolean isDisallowedSingleLine(int cp) {
        return VisibleText.isDisallowedSingleLine(cp);
    }

    static boolean isDisallowedMultiLine(int cp) {
        return VisibleText.isDisallowedMultiLine(cp);
    }
}
