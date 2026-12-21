// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.TestKindMap;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.VisibleText;

/**
 * Raw test case discovered statically from source code before normalization into a v2 {@link CaseLine}.
 */
record ScannedTestCase(
        SourceScanLanguage language,
        @Nullable String explicitKind,
        String rawTestRef,
        String framework,
        @Nullable String title,
        @Nullable String purpose,
        @Nullable String preconditions,
        @Nullable String steps,
        @Nullable String expectedResult,
        @Nullable String priority,
        String relativePath,
        @Nullable List<String> tags,
        boolean disabled) {

    static final int MAX_PATH_CHARS = TestCaseText.MAX_PATH;
    static final int MAX_TAG_COUNT = TestCaseText.MAX_TAG_COUNT;
    /** The most code points of the tags of a case joined with commas, counted as the server counts them. */
    static final int MAX_TAGS_JOINED_CHARS = TestCaseText.MAX_TAGS;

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

        static @Nullable SourceScanLanguage parse(@Nullable String raw) {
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
    CaseLine toCaseLine(@Nullable String frameworkOverride, TestKindMap kinds, long lineNumber) {
        TestCaseKey ref = TestCaseKey.of(rawTestRef, "test_ref");
        String effectiveFramework = frameworkOverride != null ? frameworkOverride : framework;
        String safePath = sanitizePath(relativePath);
        List<String> safeTags = normalizeTags(tags);

        String rawTitle = title == null || title.isBlank() ? ref.value() : title;
        String safeTitle = sanitizeSingleLineProse(rawTitle, TestCaseText.MAX_TITLE);
        if (safeTitle == null) {
            String refTitle = sanitizeSingleLineProse(ref.value(), TestCaseText.MAX_TITLE);
            safeTitle = refTitle != null ? refTitle : ref.value();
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

        String kind = TestCaseText.requiredKindCode(kinds.resolve(explicitKind, safePath), "kind");
        return new CaseLine(kind, ref, safeTitle, safePurpose, safePre, safeSteps, safeExpected, parsedPriority,
                effectiveFramework, safePath, safeTags, disabled, lineNumber);
    }

    /**
     * Sanitizes single-line QA prose the way every producer of a manifest does (the contract vectors of
     * adapters/contract/manifest-vectors.json): line breaks and tabs become spaces, the text is put in Unicode NFC, the
     * characters a field may not hold are dropped, the invisible edges are trimmed, the text is clipped to
     * {@code maxCodePoints} code points and trimmed again. Ledger IDs stay for requirement traceability.
     *
     * @return the text, or null when no visible character is left
     */
    static @Nullable String sanitizeSingleLineProse(@Nullable String raw, int maxCodePoints) {
        if (raw == null) {
            return null;
        }
        return clean(raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' '), false, maxCodePoints);
    }

    /** As {@link #sanitizeSingleLineProse}, keeping LF (CR LF and CR become LF) and TAB. */
    static @Nullable String sanitizeMultiLineProse(@Nullable String raw, int maxCodePoints) {
        if (raw == null) {
            return null;
        }
        return clean(raw, true, maxCodePoints);
    }

    /** NFC, the disallowed characters dropped, trimmed, clipped to {@code maxCodePoints} and trimmed again; null when blank. */
    private static @Nullable String clean(String raw, boolean multiLine, int maxCodePoints) {
        String trimmed = VisibleText.stripEdges(stripControlling(VisibleText.normalize(raw, multiLine), multiLine));
        String clipped = VisibleText.stripEdges(clipCodePoints(trimmed, maxCodePoints));
        return VisibleText.hasVisibleGlyph(clipped) ? clipped : null;
    }

    static @Nullable String sanitizePath(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.strip().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        String cleaned = VisibleText.stripEdges(stripControlling(
                VisibleText.normalize(Objects.requireNonNull(TestCaseKey.withoutLedgerIds(normalized)), false), false));
        if (!VisibleText.hasVisibleGlyph(cleaned) || cleaned.codePointCount(0, cleaned.length()) > MAX_PATH_CHARS) {
            return null;
        }
        return cleaned;
    }

    static List<String> normalizeTags(@Nullable List<@Nullable String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) {
            return List.of();
        }
        Set<String> unique = new TreeSet<>();
        for (int i = 0; i < rawTags.size(); i++) {
            String checked = TestCaseKey.check(rawTags.get(i), "tags[" + i + "]");
            if (checked.indexOf(',') >= 0) {
                throw new IllegalArgumentException("tag must not contain a comma: " + checked);
            }
            unique.add(checked);
        }
        List<String> ordered = new ArrayList<>(unique);
        if (ordered.size() > MAX_TAG_COUNT) {
            throw new IllegalArgumentException("more than " + MAX_TAG_COUNT + " tags on one case");
        }
        String joined = String.join(",", ordered);
        if (joined.codePointCount(0, joined.length()) > MAX_TAGS_JOINED_CHARS) {
            throw new IllegalArgumentException("joined tags exceed " + MAX_TAGS_JOINED_CHARS + " characters");
        }
        return List.copyOf(ordered);
    }

    /** The text without the characters a field may not hold (the rule of the server, {@link VisibleText}). */
    private static String stripControlling(String text, boolean multiLine) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (!(multiLine ? VisibleText.isDisallowedMultiLine(cp) : VisibleText.isDisallowedSingleLine(cp))) {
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
