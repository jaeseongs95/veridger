// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK implementation of the Veridger test manifest v2 (NDJSON) wire format, test reference normalization,
 * QA prose sanitization, ledger-ID hygiene, and retry folding. Matches the server and CLI reader contracts without
 * external dependencies or network access.
 */
public final class ManifestFormat {

    /** The Veridger test manifest format version emitted on every line. */
    public static final int FORMAT_VERSION = 2;

    /** Default tool version reported in the header line when none is configured. */
    public static final String DEFAULT_TOOL_VERSION = "18.0.0";

    /** Maximum UTF-8 bytes allowed for a normalized test reference. */
    public static final int MAX_KEY_BYTES = 512;

    /** Maximum code points allowed for tool and tool_version fields. */
    public static final int MAX_TOOL_CHARS = 100;

    /** Maximum code points allowed for the framework field. */
    public static final int MAX_FRAMEWORK_CHARS = 32;

    /** Maximum code points allowed for the QA title field. */
    public static final int MAX_TITLE_CHARS = 300;

    /** Maximum code points allowed for the QA purpose field. */
    public static final int MAX_PURPOSE_CHARS = 2000;

    /** Maximum code points allowed for the QA preconditions field. */
    public static final int MAX_PRECONDITIONS_CHARS = 2000;

    /** Maximum code points allowed for the QA steps field. */
    public static final int MAX_STEPS_CHARS = 4000;

    /** Maximum code points allowed for the QA expected_result field. */
    public static final int MAX_EXPECTED_RESULT_CHARS = 2000;

    /** Maximum code points allowed for the source path field. */
    public static final int MAX_PATH_CHARS = 1000;

    /** Maximum tags allowed on one test case. */
    public static final int MAX_TAG_COUNT = 100;

    /** Maximum characters of the comma-joined tag list. */
    public static final int MAX_TAGS_JOINED_CHARS = 1000;

    /** Maximum code points allowed for the failure/skip message field. */
    public static final int MAX_MESSAGE_CHARS = 2000;

    /** Maximum attempts recorded for a single case in one run. */
    public static final int MAX_ATTEMPTS = 100;

    /** Maximum case or result lines in a single file. */
    public static final int MAX_CASES = 100_000;

    private static final Pattern LEDGER_ID = Pattern.compile(
            "(?<![A-Za-z0-9_])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])");

    private static final Pattern CASE_KIND_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]{0,31}$");

    private static final Pattern ANSI_ESCAPE = Pattern.compile("\u001B\\[[0-?]{0,32}[ -/]{0,8}[@-~]");

    private static final Pattern FRAMEWORK_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    private ManifestFormat() {
    }

    /** Test execution outcome tokens matching Veridger TestOutcome. */
    public enum Outcome {
        PASS,
        FAIL,
        ERROR,
        SKIP
    }

    /**
     * Normalized manifest v2 case entry. {@code tags} is null when the entry says nothing of the tags, so that the server
     * keeps those it has; an empty list clears them.
     */
    public record CaseEntry(String caseKind, String testRef, String title, String purpose,
            @Nullable String preconditions, @Nullable String steps, @Nullable String expectedResult,
            @Nullable String priority, @Nullable String framework, @Nullable String path,
            @Nullable List<String> tags, boolean disabled) {

        public CaseEntry(String caseKind, String testRef, @Nullable String title, @Nullable String purpose,
                @Nullable String preconditions, @Nullable String steps, @Nullable String expectedResult,
                @Nullable String priority, @Nullable String framework, @Nullable String path,
                @Nullable List<String> tags, boolean disabled) {
            this.caseKind = normalizeCaseKind(caseKind);
            this.testRef = normalizeTestRef(testRef);
            String cleanTitle = sanitizeQaSingleLine(title, MAX_TITLE_CHARS);
            this.title = cleanTitle != null
                    ? cleanTitle
                    : Objects.requireNonNullElse(sanitizeQaSingleLine(this.testRef, MAX_TITLE_CHARS), this.testRef);
            String cleanPurpose = sanitizeQaMultiLine(purpose, MAX_PURPOSE_CHARS);
            this.purpose = cleanPurpose != null ? cleanPurpose : this.title;
            this.preconditions = sanitizeQaMultiLine(preconditions, MAX_PRECONDITIONS_CHARS);
            this.steps = sanitizeQaMultiLine(steps, MAX_STEPS_CHARS);
            this.expectedResult = sanitizeQaMultiLine(expectedResult, MAX_EXPECTED_RESULT_CHARS);
            this.priority = normalizePriority(priority);
            this.framework = frameworkLabel(framework);
            this.path = sanitizePath(path);
            this.tags = tags == null ? null : normalizeTags(tags);
            this.disabled = disabled;
        }

        public CaseEntry(String caseKind, String testRef, @Nullable String title, @Nullable String purpose,
                @Nullable String framework, @Nullable String path, @Nullable List<String> tags, boolean disabled) {
            this(caseKind, testRef, title, purpose, null, null, null, null, framework, path, tags, disabled);
        }

        /**
         * This case, disabled when it is or {@code alsoDisabled} is: the one rule for two tests or two files that name one
         * {@code test_ref}, so that their order never matters.
         */
        CaseEntry orDisabled(boolean alsoDisabled) {
            return disabled || !alsoDisabled ? this : new CaseEntry(caseKind, testRef, title, purpose, preconditions, steps,
                    expectedResult, priority, framework, path, tags, true);
        }
    }

    /** Normalized test result entry (v2). */
    public record ResultEntry(String testRef, Outcome outcome, boolean flaky, int attempts,
            @Nullable Long durationMs, @Nullable String message) {

        public ResultEntry(String testRef, @Nullable Outcome outcome, boolean flaky, int attempts,
                @Nullable Long durationMs, @Nullable String message) {
            if (outcome == null) {
                throw new IllegalArgumentException("outcome is required");
            }
            if (flaky && outcome != Outcome.PASS) {
                throw new IllegalArgumentException("flaky requires PASS outcome");
            }
            int minAttempts = flaky ? 2 : 1;
            if (attempts < minAttempts || attempts > MAX_ATTEMPTS) {
                throw new IllegalArgumentException("attempts out of range: " + attempts);
            }
            if (durationMs != null && durationMs < 0L) {
                throw new IllegalArgumentException("duration_ms must not be negative");
            }
            this.testRef = normalizeTestRef(testRef);
            this.outcome = outcome;
            this.flaky = flaky;
            this.attempts = attempts;
            this.durationMs = durationMs;
            this.message = sanitizeMessage(message);
        }
    }

    /**
     * Folds multiple attempts of the same normalized test reference into one deterministic {@link ResultEntry},
     * matching Veridger's {@code XmlCaseMerger} semantics.
     */
    public static final class ResultFold {
        private final String testRef;
        private int attempts;
        private boolean passed;
        private boolean failed;
        private @Nullable Outcome worst;
        private @Nullable String worstMessage;
        private @Nullable String failMessage;
        private @Nullable Long durationMs;
        private @Nullable Map<String, ResultFold> subFolds;

        public ResultFold(String normalizedTestRef) {
            this.testRef = normalizeTestRef(normalizedTestRef);
        }

        public void addAttempt(@Nullable Outcome outcome, @Nullable Long attemptDurationMs, @Nullable String rawMessage) {
            addAggregated(outcome, false, 1, attemptDurationMs, rawMessage);
        }

        /**
         * Records an attempt scoped to a distinct invocation bucket (for example parameterized, repeated, or dynamic
         * test invocations under one method-level {@code test_ref}). Empty or null bucket names fold retries together
         * (fail-then-pass becomes flaky PASS), whereas distinct non-empty buckets must all succeed (any failing bucket
         * produces FAIL/ERROR, never flaky PASS).
         */
        public void addInvocationAttempt(@Nullable String invocationBucket, Outcome outcome,
                @Nullable Long attemptDurationMs, @Nullable String rawMessage) {
            addAggregatedInvocation(invocationBucket, outcome, false, 1, attemptDurationMs, rawMessage);
        }

        /**
         * Records an already folded result (outcome, flaky flag and attempt count) in {@code invocationBucket}, with the
         * rules of {@link #addInvocationAttempt}: results in distinct non-empty buckets must all succeed.
         */
        public void addAggregatedInvocation(@Nullable String invocationBucket, Outcome outcome, boolean wasFlaky,
                int attemptCount, @Nullable Long attemptDurationMs, @Nullable String rawMessage) {
            if (invocationBucket == null || invocationBucket.isEmpty()) {
                addAggregated(outcome, wasFlaky, attemptCount, attemptDurationMs, rawMessage);
                return;
            }
            Map<String, ResultFold> folds = subFolds;
            if (folds == null) {
                folds = new LinkedHashMap<>();
                subFolds = folds;
            }
            ResultFold bucket = folds.computeIfAbsent(invocationBucket, ignored -> new ResultFold(testRef));
            bucket.addAggregated(outcome, wasFlaky, attemptCount, attemptDurationMs, rawMessage);
        }

        public void addAggregated(@Nullable Outcome outcome, boolean wasFlaky, int attemptCount,
                @Nullable Long attemptDurationMs, @Nullable String rawMessage) {
            if (outcome == null) {
                throw new IllegalArgumentException("outcome is required");
            }
            int count = Math.clamp(attemptCount, 1, MAX_ATTEMPTS);
            attempts = Math.min(MAX_ATTEMPTS, attempts + count);
            String msg = sanitizeMessage(rawMessage);
            if (wasFlaky) {
                recordFailure(msg);
            }
            if (outcome == Outcome.PASS) {
                passed = true;
            } else {
                recordNonPass(outcome, msg);
            }
            if (attemptDurationMs != null && attemptDurationMs >= 0L) {
                durationMs = plus(durationMs, attemptDurationMs);
            }
        }

        private void recordFailure(@Nullable String msg) {
            failed = true;
            if (failMessage == null && msg != null) {
                failMessage = msg;
            }
        }

        private void recordNonPass(Outcome outcome, @Nullable String msg) {
            if (outcome != Outcome.SKIP) {
                recordFailure(msg);
            }
            Outcome currentWorst = worst;
            if (currentWorst == null || rank(outcome) > rank(currentWorst)) {
                worst = outcome;
                worstMessage = msg;
            } else if (worstMessage == null && msg != null) {
                worstMessage = msg;
            }
        }

        /** The sum of two durations that are not negative, at most {@link Long#MAX_VALUE}; the other one when one is null. */
        private static @Nullable Long plus(@Nullable Long first, @Nullable Long second) {
            if (first == null || second == null) {
                return first == null ? second : first;
            }
            long sum = first + second;
            return sum < 0L ? Long.MAX_VALUE : sum;
        }

        public ResultEntry toResult() {
            Map<String, ResultFold> folds = subFolds;
            if (folds != null && !folds.isEmpty()) {
                return foldSubInvocations(folds);
            }
            return toRootResult();
        }

        private ResultEntry foldSubInvocations(Map<String, ResultFold> folds) {
            List<ResultEntry> entries = new ArrayList<>(folds.size() + 1);
            for (ResultFold sub : folds.values()) {
                entries.add(sub.toResult());
            }
            if (attempts > 0) {
                entries.add(toRootResult());
            }
            int totalAttempts = 0;
            Long totalDuration = null;
            Outcome worstBucket = null;
            String worstBucketMsg = null;
            boolean anyPassed = false;
            boolean anyFlaky = false;
            String firstFlakyMsg = null;
            String firstSkipMsg = null;

            for (ResultEntry r : entries) {
                totalAttempts = Math.min(MAX_ATTEMPTS, totalAttempts + r.attempts());
                totalDuration = plus(totalDuration, r.durationMs());
                if (r.outcome() == Outcome.PASS) {
                    anyPassed = true;
                    if (r.flaky()) {
                        anyFlaky = true;
                        if (firstFlakyMsg == null) {
                            firstFlakyMsg = r.message();
                        }
                    }
                } else if (r.outcome() == Outcome.SKIP) {
                    if (firstSkipMsg == null) {
                        firstSkipMsg = r.message();
                    }
                } else {
                    if (worstBucket == null || rank(r.outcome()) > rank(worstBucket)) {
                        worstBucket = r.outcome();
                        worstBucketMsg = r.message();
                    } else if (worstBucketMsg == null) {
                        worstBucketMsg = r.message();
                    }
                }
            }
            int tries = Math.clamp(totalAttempts, 1, MAX_ATTEMPTS);
            if (worstBucket != null) {
                return new ResultEntry(testRef, worstBucket, false, tries, totalDuration, worstBucketMsg);
            }
            if (anyPassed) {
                int finalTries = anyFlaky ? Math.max(2, tries) : tries;
                return new ResultEntry(testRef, Outcome.PASS, anyFlaky, finalTries, totalDuration,
                        anyFlaky ? firstFlakyMsg : null);
            }
            return new ResultEntry(testRef, Outcome.SKIP, false, tries, totalDuration, firstSkipMsg);
        }

        private ResultEntry toRootResult() {
            int tries = Math.clamp(attempts, 1, MAX_ATTEMPTS);
            if (passed) {
                boolean flaky = failed;
                int finalTries = flaky ? Math.max(2, tries) : tries;
                return new ResultEntry(testRef, Outcome.PASS, flaky, finalTries, durationMs, flaky ? failMessage : null);
            }
            Outcome finalOutcome = worst == null ? Outcome.SKIP : worst;
            return new ResultEntry(testRef, finalOutcome, false, tries, durationMs, worstMessage);
        }

        private static int rank(Outcome outcome) {
            return switch (outcome) {
                case ERROR -> 3;
                case FAIL -> 2;
                case SKIP -> 1;
                case PASS -> 0;
            };
        }
    }

    /**
     * Validates an uppercase {@code case_kind} code ({@code ^[A-Z][A-Z0-9_]{0,31}$}); a case always has one (declared, or
     * from {@link TestKindMap}), so a missing kind is refused.
     */
    public static String normalizeCaseKind(@Nullable String raw) {
        String trimmed = ManifestText.strict("case_kind", raw, false);
        if (trimmed == null) {
            throw new IllegalArgumentException("case_kind is required");
        }
        if (isMalformedCaseKind(trimmed)) {
            throw new IllegalArgumentException("invalid case_kind: " + trimmed);
        }
        return trimmed;
    }

    /** Whether {@code code} is not a kind code: upper case letters, digits and {@code _}, starting with a letter. */
    static boolean isMalformedCaseKind(String code) {
        return !CASE_KIND_PATTERN.matcher(code).matches();
    }

    /**
     * Validates an optional QA priority token ({@code P1}, {@code P2}, or {@code P3}), returning null when blank; a control
     * character is refused, also at an edge.
     */
    public static @Nullable String normalizePriority(@Nullable String raw) {
        String trimmed = ManifestText.strict("priority", raw, false);
        if (trimmed == null) {
            return null;
        }
        if ("P1".equals(trimmed) || "P2".equals(trimmed) || "P3".equals(trimmed)) {
            return trimmed;
        }
        throw new IllegalArgumentException("invalid priority: " + trimmed);
    }

    /**
     * Normalizes a test reference: applies NFC normalization, rejects control/bidirectional/unassigned characters (also at an
     * edge), strips invisible edges, enforces the 512-byte UTF-8 limit, and rejects any ledger ID.
     */
    public static String normalizeTestRef(@Nullable String raw) {
        String checked = checkIdentifierText(raw, "test_ref");
        if (checked.getBytes(StandardCharsets.UTF_8).length > MAX_KEY_BYTES) {
            throw new IllegalArgumentException("test_ref exceeds " + MAX_KEY_BYTES + " UTF-8 bytes");
        }
        return checked;
    }

    /** Alias for {@link #normalizeTestRef(String)}. */
    public static String normalizeKey(@Nullable String raw) {
        return normalizeTestRef(raw);
    }

    /** Validates an identifier text (test_ref or tag) using the same rules as Veridger's {@code TestCaseKey.check}. */
    public static String checkIdentifierText(@Nullable String raw, String field) {
        if (raw == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        String text = ManifestText.strict(field, raw, false);
        if (text == null) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        if (LEDGER_ID.matcher(text).find()) {
            throw new IllegalArgumentException(field + " must not contain a ledger ID");
        }
        return text;
    }

    /** Returns true when {@code text} contains a Veridger ledger record identifier. */
    public static boolean containsLedgerId(@Nullable String text) {
        return text != null && LEDGER_ID.matcher(text).find();
    }

    /** Replaces every ledger ID in free text with {@code [id]}. */
    public static @Nullable String maskLedgerIds(@Nullable String text) {
        return text == null ? null : maskLedgerIdsNonNull(text);
    }

    static String maskLedgerIdsNonNull(String text) {
        return LEDGER_ID.matcher(text).replaceAll("[id]");
    }

    /**
     * Sanitizes single-line QA prose ({@code title}): collapses newlines/tabs to spaces, applies Unicode NFC,
     * preserves ledger IDs for requirement traceability, strips disallowed control/Bidi characters, and clips to
     * {@code maxCodePoints}.
     */
    public static @Nullable String sanitizeQaSingleLine(@Nullable String raw, int maxCodePoints) {
        return ManifestText.cleaned(raw, false, maxCodePoints);
    }

    /**
     * Sanitizes multi-line QA prose ({@code purpose}, {@code preconditions}, {@code steps}, {@code expected_result}):
     * normalizes line endings to LF, applies Unicode NFC, preserves ledger IDs and LF/TAB, strips disallowed
     * control/Bidi characters, and clips to {@code maxCodePoints}.
     */
    public static @Nullable String sanitizeQaMultiLine(@Nullable String raw, int maxCodePoints) {
        return ManifestText.cleaned(raw, true, maxCodePoints);
    }

    /** Validates and normalizes the framework name that a build sets for its cases, returning null when blank. */
    public static @Nullable String sanitizeFramework(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String stripped = raw.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        String masked = maskLedgerIdsNonNull(stripped);
        if (!FRAMEWORK_NAME.matcher(masked).matches()) {
            throw new IllegalArgumentException("invalid framework name");
        }
        return masked;
    }

    /**
     * The framework of a case as the server takes it: any one-line text, with ledger IDs masked; a control character or more
     * than {@value #MAX_FRAMEWORK_CHARS} characters are refused.
     */
    private static @Nullable String frameworkLabel(@Nullable String raw) {
        String text = ManifestText.strict("framework", raw, false);
        if (text == null) {
            return null;
        }
        String masked = maskLedgerIdsNonNull(text);
        if (ManifestText.length(masked) > MAX_FRAMEWORK_CHARS) {
            throw new IllegalArgumentException("framework is longer than " + MAX_FRAMEWORK_CHARS + " characters");
        }
        return masked;
    }

    /** Masks ledger IDs, strips whitespace and control chars, and clips free text to {@code maxCodePoints}. */
    public static @Nullable String sanitizeFreeText(@Nullable String raw, int maxCodePoints) {
        if (raw == null) {
            return null;
        }
        String cleaned = ManifestText.stripEdges(ManifestText.withoutDisallowed(maskLedgerIdsNonNull(raw), false));
        if (cleaned.isEmpty()) {
            return null;
        }
        return ManifestText.clip(cleaned, maxCodePoints);
    }

    /** Normalizes a relative source path to forward slashes, masks ledger IDs, and drops overly long paths. */
    public static @Nullable String sanitizePath(@Nullable String raw) {
        String cleaned = ManifestText.cleaned(raw, false);
        if (cleaned == null) {
            return null;
        }
        String normalized = cleaned.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        String masked = maskLedgerIdsNonNull(ManifestText.stripEdges(normalized));
        return masked.isEmpty() || ManifestText.length(masked) > MAX_PATH_CHARS ? null : masked;
    }

    /**
     * Extracts the first non-blank line of a failure or skip message (never stack traces or output), strips ANSI
     * escape codes, masks ledger IDs, and clips to {@value #MAX_MESSAGE_CHARS} code points.
     */
    public static @Nullable String sanitizeMessage(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String noAnsi = ANSI_ESCAPE.matcher(raw).replaceAll("");
        String first = firstNonBlankLine(noAnsi);
        if (first == null) {
            return null;
        }
        return sanitizeFreeText(first, MAX_MESSAGE_CHARS);
    }

    /**
     * Normalizes, deduplicates, and sorts tags. Rejects null or blank tags and tags containing commas, control
     * characters, or ledger IDs, and enforces Veridger's limits of the distinct tags and of their comma-joined characters.
     */
    public static List<String> normalizeTags(@Nullable List<? extends @Nullable String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> sorted = new TreeSet<>();
        for (@Nullable String raw : rawTags) {
            if (raw == null) {
                throw new IllegalArgumentException("tags is required");
            }
            String checked = checkIdentifierText(raw, "tags");
            if (checked.indexOf(',') >= 0) {
                throw new IllegalArgumentException("tag must not contain a comma");
            }
            sorted.add(checked);
        }
        if (sorted.size() > MAX_TAG_COUNT) {
            throw new IllegalArgumentException("more than " + MAX_TAG_COUNT + " tags on one case");
        }
        int joinedLength = 0;
        for (String tag : sorted) {
            if (joinedLength > 0) {
                joinedLength++;
            }
            joinedLength += ManifestText.length(tag);
        }
        if (joinedLength > MAX_TAGS_JOINED_CHARS) {
            throw new IllegalArgumentException("joined tags exceed " + MAX_TAGS_JOINED_CHARS + " characters");
        }
        return List.copyOf(sorted);
    }

    /** Formats a Veridger test manifest v2 header line matching {@code TestNdjsonWriter} field order. */
    public static String formatHeader(@Nullable String tool, @Nullable String toolVersion) {
        StringBuilder sb = new StringBuilder(96);
        sb.append("{\"format_version\":").append(FORMAT_VERSION).append(",\"kind\":\"header\"");
        String safeTool = sanitizeFreeText(tool, MAX_TOOL_CHARS);
        String safeVersion = sanitizeFreeText(toolVersion, MAX_TOOL_CHARS);
        appendStringField(sb, "tool", safeTool);
        appendStringField(sb, "tool_version", safeVersion);
        sb.append('}');
        return sb.toString();
    }

    /** Formats a Veridger test manifest v2 case line matching {@code TestNdjsonWriter} field order. */
    public static String formatCase(CaseEntry entry) {
        Objects.requireNonNull(entry, "entry is required");
        StringBuilder sb = new StringBuilder(224);
        sb.append("{\"format_version\":").append(FORMAT_VERSION).append(",\"kind\":\"case\"");
        appendStringField(sb, "case_kind", entry.caseKind());
        appendStringField(sb, "test_ref", entry.testRef());
        appendStringField(sb, "title", entry.title());
        appendStringField(sb, "purpose", entry.purpose());
        appendStringField(sb, "preconditions", entry.preconditions());
        appendStringField(sb, "steps", entry.steps());
        appendStringField(sb, "expected_result", entry.expectedResult());
        appendStringField(sb, "priority", entry.priority());
        appendStringField(sb, "framework", entry.framework());
        appendStringField(sb, "path", entry.path());
        List<String> tags = entry.tags();
        if (tags != null) {
            sb.append(",\"tags\":[");
            for (int i = 0; i < tags.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendJsonString(sb, tags.get(i));
            }
            sb.append(']');
        }
        if (entry.disabled()) {
            sb.append(",\"disabled\":true");
        }
        sb.append('}');
        return sb.toString();
    }

    /** Formats a Veridger test manifest v2 result line matching {@code TestNdjsonWriter} field order. */
    public static String formatResult(ResultEntry entry) {
        Objects.requireNonNull(entry, "entry is required");
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"format_version\":").append(FORMAT_VERSION).append(",\"kind\":\"result\"");
        appendStringField(sb, "test_ref", entry.testRef());
        appendStringField(sb, "outcome", entry.outcome().name());
        if (entry.flaky()) {
            sb.append(",\"flaky\":true");
        }
        if (entry.attempts() != 1) {
            sb.append(",\"attempts\":").append(entry.attempts());
        }
        Long durationMs = entry.durationMs();
        if (durationMs != null) {
            sb.append(",\"duration_ms\":").append(durationMs.longValue());
        }
        appendStringField(sb, "message", entry.message());
        sb.append('}');
        return sb.toString();
    }

    private static void appendStringField(StringBuilder sb, String field, @Nullable String value) {
        if (value != null) {
            sb.append(",\"").append(field).append("\":");
            appendJsonString(sb, value);
        }
    }

    /** RFC 8259 JSON string escaping. */
    static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\b':
                    sb.append("\\b");
                    break;
                case '\f':
                    sb.append("\\f");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    private static @Nullable String firstNonBlankLine(String text) {
        int start = 0;
        int linesSeen = 0;
        int len = text.length();
        while (start <= len && linesSeen < 64) {
            int nl = text.indexOf('\n', start);
            int end = nl < 0 ? len : nl;
            int lineEnd = end > start && text.charAt(end - 1) == '\r' ? end - 1 : end;
            String candidate = text.substring(start, lineEnd).strip();
            if (!candidate.isEmpty()) {
                return candidate;
            }
            linesSeen++;
            if (nl < 0) {
                break;
            }
            start = nl + 1;
        }
        return null;
    }
}
