// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.veridger.application.admin.TestCaseV17Renumbering;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;

/**
 * Raw test case discovered statically from source code before normalization into a v2 {@link CaseLine}.
 */
record ScannedTestCase(
        SourceScanLanguage language,
        String explicitKind,
        String rawTestRef,
        String framework,
        String title,
        String purpose,
        String preconditions,
        String steps,
        String expectedResult,
        String priority,
        String relativePath,
        List<String> tags,
        boolean disabled) {

    static final int MAX_PATH_CHARS = 1000;
    static final int MAX_TAG_COUNT = 100;
    static final int MAX_TAGS_JOINED_CHARS = 1000;
    private static final Set<Integer> CONTROLLING_TYPES = Set.of(
            (int) Character.CONTROL,
            (int) Character.FORMAT,
            (int) Character.SURROGATE,
            (int) Character.UNASSIGNED,
            (int) Character.PRIVATE_USE,
            (int) Character.LINE_SEPARATOR,
            (int) Character.PARAGRAPH_SEPARATOR);

    enum SourceScanLanguage {
        JAVA("java"),
        JS("js"),
        PYTHON("python");

        private static final Set<String> JS_ALIASES = Set.of("js", "ts", "javascript", "typescript", "node");
        private static final Set<String> PY_ALIASES = Set.of("py", "python");

        private final String token;

        SourceScanLanguage(String token) {
            this.token = token;
        }

        String token() {
            return token;
        }

        static SourceScanLanguage parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String norm = raw.strip().toLowerCase(Locale.ROOT);
            if ("java".equals(norm)) {
                return JAVA;
            }
            if (JS_ALIASES.contains(norm)) {
                return JS;
            }
            if (PY_ALIASES.contains(norm)) {
                return PYTHON;
            }
            return null;
        }
    }

    /** Converts this statically scanned case into a validated Veridger test manifest v2 {@link CaseLine}. */
    CaseLine toCaseLine(String frameworkOverride, String defaultKindOverride, long lineNumber) {
        TestCaseKey ref = TestCaseKey.of(rawTestRef, "test_ref");
        String effectiveFramework = frameworkOverride != null ? frameworkOverride : framework;
        String safePath = sanitizePath(relativePath);
        List<String> safeTags = normalizeTags(tags);

        String rawTitle = title == null || title.isBlank() ? ref.value() : title;
        String safeTitle = sanitizeSingleLineProse(rawTitle, TestCaseText.MAX_TITLE);
        if (safeTitle == null) {
            safeTitle = sanitizeSingleLineProse(ref.value(), TestCaseText.MAX_TITLE);
        }
        String rawPurpose = purpose != null && !purpose.isBlank() ? purpose : safeTitle;
        String safePurpose = sanitizeMultiLineProse(rawPurpose, TestCaseText.MAX_PURPOSE);
        if (safePurpose == null) {
            safePurpose = safeTitle;
        }
        String safePre = sanitizeMultiLineProse(preconditions, TestCaseText.MAX_PRECONDITIONS);
        String safeSteps = sanitizeMultiLineProse(steps, TestCaseText.MAX_STEPS);
        String safeExpected = sanitizeMultiLineProse(expectedResult, TestCaseText.MAX_EXPECTED_RESULT);
        TestCasePriority parsedPriority = TestCaseText.optionalPriority(priority, "priority");

        String kind = resolveKind(explicitKind, defaultKindOverride, ref.value(), safePath, safeTags);
        return new CaseLine(kind, ref, safeTitle, safePurpose, safePre, safeSteps, safeExpected, parsedPriority,
                effectiveFramework, safePath, safeTags, disabled, lineNumber);
    }

    private static String resolveKind(String explicitKind, String defaultKindOverride, String testRef, String path,
            List<String> tags) {
        if (explicitKind != null && !explicitKind.isBlank()) {
            return TestCaseText.requiredKindCode(explicitKind, "kind");
        }
        if (defaultKindOverride != null && !defaultKindOverride.isBlank()) {
            return TestCaseText.requiredKindCode(defaultKindOverride, "default_kind");
        }
        String joinedTags = tags == null || tags.isEmpty() ? null : String.join(",", tags);
        return TestCaseV17Renumbering.inferKind("UNIT", testRef, path, joinedTags);
    }

    /** Sanitizes single-line QA prose (preserves ledger IDs for requirement traceability; strips control/Bidi). */
    static String sanitizeSingleLineProse(String raw, int maxCodePoints) {
        if (raw == null) {
            return null;
        }
        String collapsed = raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').strip();
        if (collapsed.isEmpty()) {
            return null;
        }
        String cleaned = stripControlling(collapsed, false).strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        return clipCodePoints(cleaned, maxCodePoints);
    }

    /** Sanitizes multi-line QA prose (preserves ledger IDs, LF and TAB; strips other control/Bidi). */
    static String sanitizeMultiLineProse(String raw, int maxCodePoints) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.replace("\r\n", "\n").replace('\r', '\n').strip();
        if (normalized.isEmpty()) {
            return null;
        }
        String cleaned = stripControlling(normalized, true).strip();
        if (cleaned.isEmpty()) {
            return null;
        }
        return clipCodePoints(cleaned, maxCodePoints);
    }

    static String sanitizePath(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.strip().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        String cleaned = stripControlling(TestCaseKey.withoutLedgerIds(normalized), false).strip();
        if (cleaned.isEmpty() || cleaned.codePointCount(0, cleaned.length()) > MAX_PATH_CHARS) {
            return null;
        }
        return cleaned;
    }

    static List<String> normalizeTags(List<String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new TreeSet<>();
        for (String tag : rawTags) {
            if (tag == null || tag.isBlank()) {
                continue;
            }
            String checked = TestCaseKey.check(tag, "tags");
            if (checked.indexOf(',') >= 0) {
                throw new IllegalArgumentException("tag must not contain a comma: " + checked);
            }
            unique.add(checked);
        }
        List<String> ordered = new ArrayList<>(unique);
        if (ordered.size() > MAX_TAG_COUNT) {
            throw new IllegalArgumentException("more than " + MAX_TAG_COUNT + " tags on one case");
        }
        if (String.join(",", ordered).length() > MAX_TAGS_JOINED_CHARS) {
            throw new IllegalArgumentException("joined tags exceed " + MAX_TAGS_JOINED_CHARS + " characters");
        }
        return List.copyOf(ordered);
    }

    private static String stripControlling(String text, boolean allowLfTab) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if ((allowLfTab && (cp == '\n' || cp == '\t')) || !CONTROLLING_TYPES.contains(Character.getType(cp))) {
                out.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    private static String clipCodePoints(String text, int maxCodePoints) {
        if (text.length() <= maxCodePoints || text.codePointCount(0, text.length()) <= maxCodePoints) {
            return text;
        }
        int end = text.offsetByCodePoints(0, maxCodePoints);
        return text.substring(0, end);
    }
}
