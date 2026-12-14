// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Pure-JDK implementation of the Veridger test manifest v1 (NDJSON) wire format, key normalization, ledger-ID hygiene,
 * and retry folding. Matches the server and CLI reader contracts without external dependencies or network access.
 */
public final class ManifestFormat {

    /** The Veridger test manifest format version emitted on every line. */
    public static final int FORMAT_VERSION = 1;

    /** Default tool version reported in the header line when none is configured. */
    public static final String DEFAULT_TOOL_VERSION = "16.0.0";

    /** Maximum UTF-8 bytes allowed for a normalized test case key. */
    public static final int MAX_KEY_BYTES = 512;

    /** Maximum code points allowed for tool and tool_version fields. */
    public static final int MAX_TOOL_CHARS = 100;

    /** Maximum code points allowed for the framework field. */
    public static final int MAX_FRAMEWORK_CHARS = 32;

    /** Maximum code points allowed for the test display name field. */
    public static final int MAX_NAME_CHARS = 500;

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
            "(?<![A-Za-z0-9_])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TC|TP|TR)-[0-9]{1,18}(?![0-9])");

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

    /** Normalized manifest case entry. */
    public static final class CaseEntry {
        private final String key;
        private final String framework;
        private final String name;
        private final String path;
        private final List<String> tags;
        private final boolean disabled;

        public CaseEntry(String key, String framework, String name, String path, List<String> tags, boolean disabled) {
            this.key = normalizeKey(key);
            this.framework = sanitizeFramework(framework);
            this.name = sanitizeFreeText(name, MAX_NAME_CHARS);
            this.path = sanitizePath(path);
            this.tags = normalizeTags(tags);
            this.disabled = disabled;
        }

        public String key() {
            return key;
        }

        public String framework() {
            return framework;
        }

        public String name() {
            return name;
        }

        public String path() {
            return path;
        }

        public List<String> tags() {
            return tags;
        }

        public boolean disabled() {
            return disabled;
        }
    }

    /** Normalized test result entry. */
    public static final class ResultEntry {
        private final String key;
        private final Outcome outcome;
        private final boolean flaky;
        private final int attempts;
        private final Long durationMs;
        private final String message;

        public ResultEntry(String key, Outcome outcome, boolean flaky, int attempts, Long durationMs, String message) {
            this.key = normalizeKey(key);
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
            if (durationMs != null && durationMs.longValue() < 0L) {
                throw new IllegalArgumentException("duration_ms must not be negative");
            }
            this.outcome = outcome;
            this.flaky = flaky;
            this.attempts = attempts;
            this.durationMs = durationMs;
            this.message = sanitizeMessage(message);
        }

        public String key() {
            return key;
        }

        public Outcome outcome() {
            return outcome;
        }

        public boolean flaky() {
            return flaky;
        }

        public int attempts() {
            return attempts;
        }

        public Long durationMs() {
            return durationMs;
        }

        public String message() {
            return message;
        }
    }

    /**
     * Folds multiple attempts of the same normalized test case key into one deterministic {@link ResultEntry},
     * matching Veridger's {@code XmlCaseMerger} semantics.
     */
    public static final class ResultFold {
        private final String key;
        private int attempts;
        private boolean passed;
        private boolean failed;
        private Outcome worst;
        private String worstMessage;
        private String failMessage;
        private Long durationMs;

        public ResultFold(String normalizedKey) {
            this.key = normalizeKey(normalizedKey);
        }

        public void addAttempt(Outcome outcome, Long attemptDurationMs, String rawMessage) {
            addAggregated(outcome, false, 1, attemptDurationMs, rawMessage);
        }

        public void addAggregated(Outcome outcome, boolean wasFlaky, int attemptCount, Long attemptDurationMs,
                String rawMessage) {
            if (outcome == null) {
                throw new IllegalArgumentException("outcome is required");
            }
            int count = Math.max(1, Math.min(attemptCount, MAX_ATTEMPTS));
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
            accumulateDuration(attemptDurationMs);
        }

        private void recordFailure(String msg) {
            failed = true;
            if (failMessage == null && msg != null) {
                failMessage = msg;
            }
        }

        private void recordNonPass(Outcome outcome, String msg) {
            if (outcome != Outcome.SKIP) {
                recordFailure(msg);
            }
            if (worst == null || rank(outcome) > rank(worst)) {
                worst = outcome;
                worstMessage = msg;
            } else if (worstMessage == null && msg != null) {
                worstMessage = msg;
            }
        }

        private void accumulateDuration(Long attemptDurationMs) {
            if (attemptDurationMs == null || attemptDurationMs.longValue() < 0L) {
                return;
            }
            if (durationMs == null) {
                durationMs = attemptDurationMs;
                return;
            }
            long sum = durationMs.longValue() + attemptDurationMs.longValue();
            durationMs = Long.valueOf(sum < 0L ? Long.MAX_VALUE : sum);
        }

        public ResultEntry toResult() {
            int tries = Math.max(1, Math.min(attempts, MAX_ATTEMPTS));
            if (passed) {
                boolean flaky = failed;
                int finalTries = flaky ? Math.max(2, tries) : tries;
                return new ResultEntry(key, Outcome.PASS, flaky, finalTries, durationMs, flaky ? failMessage : null);
            }
            Outcome finalOutcome = worst == null ? Outcome.SKIP : worst;
            return new ResultEntry(key, finalOutcome, false, tries, durationMs, worstMessage);
        }

        private static int rank(Outcome outcome) {
            switch (outcome) {
                case ERROR:
                    return 3;
                case FAIL:
                    return 2;
                case SKIP:
                    return 1;
                case PASS:
                default:
                    return 0;
            }
        }
    }

    /**
     * Normalizes a test case key: strips Unicode whitespace, applies NFC normalization, enforces the 512-byte UTF-8
     * limit, rejects control/bidirectional/unassigned characters, and rejects any ledger ID.
     */
    public static String normalizeKey(String raw) {
        String checked = checkIdentifierText(raw, "key");
        if (checked.getBytes(StandardCharsets.UTF_8).length > MAX_KEY_BYTES) {
            throw new IllegalArgumentException("test case key exceeds " + MAX_KEY_BYTES + " UTF-8 bytes");
        }
        return checked;
    }

    /** Validates an identifier text (key or tag) using the same rules as Veridger's {@code TestCaseKey.check}. */
    public static String checkIdentifierText(String raw, String field) {
        if (raw == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        String text = Normalizer.normalize(raw.strip(), Normalizer.Form.NFC);
        if (text.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (isControlling(cp)) {
                throw new IllegalArgumentException(
                        field + " contains forbidden control or format code point U+" + Integer.toHexString(cp));
            }
            i += Character.charCount(cp);
        }
        if (LEDGER_ID.matcher(text).find()) {
            throw new IllegalArgumentException(field + " must not contain a ledger ID");
        }
        return text;
    }

    /** Returns true when {@code text} contains a Veridger ledger record identifier. */
    public static boolean containsLedgerId(String text) {
        return text != null && LEDGER_ID.matcher(text).find();
    }

    /** Replaces every ledger ID in free text with {@code [id]}. */
    public static String maskLedgerIds(String text) {
        return text == null ? null : LEDGER_ID.matcher(text).replaceAll("[id]");
    }

    /** Validates and normalizes an optional framework name, returning null when blank. */
    public static String sanitizeFramework(String raw) {
        if (raw == null) {
            return null;
        }
        String stripped = raw.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        String masked = maskLedgerIds(stripped);
        if (!FRAMEWORK_NAME.matcher(masked).matches()) {
            throw new IllegalArgumentException("invalid framework name");
        }
        return masked;
    }

    /** Masks ledger IDs, strips whitespace, and clips free text to {@code maxCodePoints}. */
    public static String sanitizeFreeText(String raw, int maxCodePoints) {
        if (raw == null) {
            return null;
        }
        String stripped = raw.strip();
        if (stripped.isEmpty()) {
            return null;
        }
        String cleaned = stripControlChars(maskLedgerIds(stripped));
        if (cleaned.isEmpty()) {
            return null;
        }
        return clipCodePoints(cleaned, maxCodePoints);
    }

    /** Normalizes a relative source path to forward slashes, masks ledger IDs, and drops overly long paths. */
    public static String sanitizePath(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.strip().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        if (normalized.isEmpty()) {
            return null;
        }
        String masked = stripControlChars(maskLedgerIds(normalized));
        if (masked.isEmpty() || masked.codePointCount(0, masked.length()) > MAX_PATH_CHARS) {
            return null;
        }
        return masked;
    }

    /**
     * Extracts the first non-blank line of a failure or skip message (never stack traces or output), strips ANSI
     * escape codes, masks ledger IDs, and clips to {@value #MAX_MESSAGE_CHARS} code points.
     */
    public static String sanitizeMessage(String raw) {
        if (raw == null) {
            return null;
        }
        String noAnsi = ANSI_ESCAPE.matcher(raw).replaceAll("");
        String first = firstNonBlankLine(noAnsi);
        if (first == null) {
            return null;
        }
        String masked = stripControlChars(maskLedgerIds(first));
        if (masked.isEmpty()) {
            return null;
        }
        return clipCodePoints(masked, MAX_MESSAGE_CHARS);
    }

    /**
     * Normalizes, deduplicates, and sorts tags. Rejects tags containing commas, control characters, or ledger IDs,
     * and enforces Veridger's tag count and comma-joined character limits.
     */
    public static List<String> normalizeTags(List<String> rawTags) {
        if (rawTags == null || rawTags.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> sorted = new TreeSet<>();
        for (String raw : rawTags) {
            if (raw == null || raw.isBlank()) {
                continue;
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
            joinedLength += tag.length();
        }
        if (joinedLength > MAX_TAGS_JOINED_CHARS) {
            throw new IllegalArgumentException("joined tags exceed " + MAX_TAGS_JOINED_CHARS + " characters");
        }
        return Collections.unmodifiableList(new ArrayList<>(sorted));
    }

    /** Formats a Veridger test manifest v1 header line matching {@code TestNdjsonWriter} field order. */
    public static String formatHeader(String tool, String toolVersion) {
        StringBuilder sb = new StringBuilder(96);
        sb.append("{\"format_version\":").append(FORMAT_VERSION).append(",\"kind\":\"header\"");
        String safeTool = sanitizeFreeText(tool, MAX_TOOL_CHARS);
        String safeVersion = sanitizeFreeText(toolVersion, MAX_TOOL_CHARS);
        appendStringField(sb, "tool", safeTool);
        appendStringField(sb, "tool_version", safeVersion);
        sb.append('}');
        return sb.toString();
    }

    /** Formats a Veridger test manifest v1 case line matching {@code TestNdjsonWriter} field order. */
    public static String formatCase(CaseEntry entry) {
        Objects.requireNonNull(entry, "entry is required");
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"format_version\":").append(FORMAT_VERSION).append(",\"kind\":\"case\"");
        appendStringField(sb, "key", entry.key());
        appendStringField(sb, "framework", entry.framework());
        appendStringField(sb, "name", entry.name());
        appendStringField(sb, "path", entry.path());
        if (!entry.tags().isEmpty()) {
            sb.append(",\"tags\":[");
            for (int i = 0; i < entry.tags().size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                appendJsonString(sb, entry.tags().get(i));
            }
            sb.append(']');
        }
        if (entry.disabled()) {
            sb.append(",\"disabled\":true");
        }
        sb.append('}');
        return sb.toString();
    }

    /** Formats a Veridger test manifest v1 result line matching {@code TestNdjsonWriter} field order. */
    public static String formatResult(ResultEntry entry) {
        Objects.requireNonNull(entry, "entry is required");
        StringBuilder sb = new StringBuilder(160);
        sb.append("{\"format_version\":").append(FORMAT_VERSION).append(",\"kind\":\"result\"");
        appendStringField(sb, "key", entry.key());
        appendStringField(sb, "outcome", entry.outcome().name());
        if (entry.flaky()) {
            sb.append(",\"flaky\":true");
        }
        if (entry.attempts() != 1) {
            sb.append(",\"attempts\":").append(entry.attempts());
        }
        if (entry.durationMs() != null) {
            sb.append(",\"duration_ms\":").append(entry.durationMs().longValue());
        }
        appendStringField(sb, "message", entry.message());
        sb.append('}');
        return sb.toString();
    }

    private static void appendStringField(StringBuilder sb, String field, String value) {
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
                        sb.append(String.format("\\u%04x", Integer.valueOf(c)));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
    }

    private static String firstNonBlankLine(String text) {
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

    private static String stripControlChars(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (!isControlling(cp)) {
                sb.appendCodePoint(cp);
            }
            i += Character.charCount(cp);
        }
        return sb.toString().strip();
    }

    private static String clipCodePoints(String value, int maxCodePoints) {
        if (value.codePointCount(0, value.length()) <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints));
    }

    private static boolean isControlling(int cp) {
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.UNASSIGNED || type == Character.PRIVATE_USE
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }
}
