// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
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

    /**
     * Converts this statically scanned case into a validated Veridger test manifest v2 {@link CaseLine}. The texts are made to
     * fit their fields ({@link VisibleText#clipped}), as every producer of a manifest does (the contract vectors of
     * adapters/contract/manifest-vectors.json); ledger IDs in them stay for requirement traceability. The tags and the priority
     * are refused instead ({@link TestCaseText}). A source without a tag says nothing about tags, so the line has none and the
     * case keeps the tags it has.
     */
    CaseLine toCaseLine(@Nullable String frameworkOverride, TestKindMap kinds, long lineNumber) {
        TestCaseKey ref = TestCaseKey.of(rawTestRef, "test_ref");
        String effectiveFramework = frameworkOverride != null ? frameworkOverride : framework;
        String safePath = sanitizePath(relativePath);
        List<String> safeTags = tags == null || tags.isEmpty() ? null : TestCaseText.tags("tags", tags);

        String safeTitle = VisibleText.clipped(title, false, TestCaseText.MAX_TITLE);
        if (safeTitle == null) {
            safeTitle = Objects.requireNonNullElse(VisibleText.clipped(ref.value(), false, TestCaseText.MAX_TITLE), ref.value());
        }
        String safePurpose = Objects.requireNonNullElse(VisibleText.clipped(purpose, true, TestCaseText.MAX_PURPOSE), safeTitle);
        String safePre = VisibleText.clipped(preconditions, true, TestCaseText.MAX_PRECONDITIONS);
        String safeSteps = VisibleText.clipped(steps, true, TestCaseText.MAX_STEPS);
        String safeExpected = VisibleText.clipped(expectedResult, true, TestCaseText.MAX_EXPECTED_RESULT);
        TestCasePriority parsedPriority = TestCaseText.optionalPriority(priority, "priority");

        String kind = TestCaseText.requiredKindCode(kinds.resolve(explicitKind, safePath), "kind");
        return new CaseLine(kind, ref, safeTitle, safePurpose, safePre, safeSteps, safeExpected, parsedPriority,
                effectiveFramework, safePath, safeTags, disabled, lineNumber);
    }

    /** The path with {@code /} and without a leading {@code ./}; null when nothing visible is left or it is too long to keep. */
    static @Nullable String sanitizePath(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.strip().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        String cleaned = VisibleText.clipped(TestCaseKey.withoutLedgerIds(normalized), false, Integer.MAX_VALUE);
        if (cleaned == null || cleaned.codePointCount(0, cleaned.length()) > MAX_PATH_CHARS) {
            return null;
        }
        return cleaned;
    }
}
