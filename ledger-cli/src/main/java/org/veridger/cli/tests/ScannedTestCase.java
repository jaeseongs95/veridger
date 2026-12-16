// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.tests;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import org.veridger.application.tests.ingest.TestRecord.CaseLine;
import org.veridger.domain.value.TestCaseKey;

/**
 * Raw test case discovered statically from source code before normalization into a {@link CaseLine}.
 */
record ScannedTestCase(
        SourceScanLanguage language,
        String rawKey,
        String framework,
        String name,
        String relativePath,
        List<String> tags,
        boolean disabled) {

    static final int MAX_NAME_CHARS = 500;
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

    /** Converts this statically scanned case into a validated Veridger test manifest v1 {@link CaseLine}. */
    CaseLine toCaseLine(String frameworkOverride, long lineNumber) {
        TestCaseKey key = TestCaseKey.of(rawKey, "key");
        String effectiveFramework = frameworkOverride != null ? frameworkOverride : framework;
        String safeName = sanitizeFreeText(name == null || name.isBlank() ? key.value() : name, MAX_NAME_CHARS);
        if (safeName == null) {
            safeName = sanitizeFreeText(key.value(), MAX_NAME_CHARS);
        }
        String safePath = sanitizePath(relativePath);
        List<String> safeTags = normalizeTags(tags);
        return new CaseLine(key, effectiveFramework, safeName, safePath, safeTags, disabled, lineNumber);
    }

    static String sanitizeFreeText(String raw, int maxCodePoints) {
        if (raw == null) {
            return null;
        }
        String stripped = raw.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        String masked = TestCaseKey.withoutLedgerIds(stripped);
        String cleaned = stripControlling(masked).strip();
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
        String cleaned = stripControlling(TestCaseKey.withoutLedgerIds(normalized)).strip();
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

    private static String stripControlling(String text) {
        StringBuilder out = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (!CONTROLLING_TYPES.contains(Character.getType(cp))) {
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
