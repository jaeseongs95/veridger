// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-JDK merger for multiple Veridger test manifest v2 NDJSON files produced across forked JVM workers or build
 * sub-tasks (for example Maven Surefire multi-fork or Gradle parallel test tasks).
 *
 * <p>In {@code manifest} mode, deduplicates {@code test_ref} entries while filling missing optional QA metadata,
 * merging tags, and preserving {@code disabled=true}. In {@code results} mode, folds repeated attempts for the same
 * {@code test_ref} into one deterministic result (marking fail-then-pass retries as {@code PASS}, {@code flaky=true},
 * {@code attempts>=2}). Refuses missing/unknown {@code format_version}, duplicate JSON fields, project fields, and
 * ledger IDs in {@code test_ref} or {@code tags}.
 */
public final class VeridgerNdjsonMerger {

    public static final String DEFAULT_TOOL_NAME = "veridger-ndjson-merger";

    private static final Set<String> FORBIDDEN_PROJECT_FIELDS = Set.of(
            "project", "project_id", "projectId", "projectID");

    private VeridgerNdjsonMerger() {
    }

    /**
     * CLI entry point:
     * {@code --mode=<manifest|results> --out=<file> [--tool=<name>] [--tool-version=<ver>] <input-file>...}.
     */
    public static void main(String[] args) throws IOException {
        run(args);
    }

    public static int run(String[] args) throws IOException {
        String mode = null;
        String out = null;
        String tool = DEFAULT_TOOL_NAME;
        String toolVersion = ManifestFormat.DEFAULT_TOOL_VERSION;
        List<Path> inputs = new ArrayList<>();

        for (String arg : args) {
            if (arg.startsWith("--mode=")) {
                mode = arg.substring("--mode=".length());
            } else if (arg.startsWith("--out=")) {
                out = arg.substring("--out=".length());
            } else if (arg.startsWith("--tool=")) {
                tool = arg.substring("--tool=".length());
            } else if (arg.startsWith("--tool-version=")) {
                toolVersion = arg.substring("--tool-version=".length());
            } else if (arg.startsWith("--")) {
                throw new IllegalArgumentException("unknown option: " + arg);
            } else {
                inputs.add(Path.of(arg).toAbsolutePath().normalize());
            }
        }
        if (out == null || out.isBlank()) {
            throw new IllegalArgumentException("--out=<file> is required");
        }
        if (inputs.isEmpty()) {
            throw new IllegalArgumentException("at least one input NDJSON file is required");
        }
        if ("manifest".equals(mode)) {
            return mergeManifests(inputs, out, tool, toolVersion);
        }
        if ("results".equals(mode)) {
            return mergeResults(inputs, out, tool, toolVersion);
        }
        throw new IllegalArgumentException("--mode must be 'manifest' or 'results'");
    }

    /** Merges multiple manifest v2 NDJSON files into one deduplicated manifest file. */
    public static int mergeManifests(List<Path> inputs, String out, String tool, String toolVersion)
            throws IOException {
        Map<String, ManifestFormat.CaseEntry> cases = new LinkedHashMap<>();
        for (Path input : inputs) {
            readFile(input, true, cases, null);
        }
        List<String> lines = new ArrayList<>(cases.size() + 1);
        lines.add(ManifestFormat.formatHeader(tool, toolVersion));
        for (ManifestFormat.CaseEntry entry : cases.values()) {
            lines.add(ManifestFormat.formatCase(entry));
        }
        SafeFileWriter.writeLinesAtomically(out, lines);
        return cases.size();
    }

    /** Merges multiple results v2 NDJSON files into one folded results file. */
    public static int mergeResults(List<Path> inputs, String out, String tool, String toolVersion)
            throws IOException {
        Map<String, ManifestFormat.ResultFold> folds = new LinkedHashMap<>();
        for (Path input : inputs) {
            readFile(input, false, null, folds);
        }
        List<String> lines = new ArrayList<>(folds.size() + 1);
        lines.add(ManifestFormat.formatHeader(tool, toolVersion));
        for (ManifestFormat.ResultFold fold : folds.values()) {
            lines.add(ManifestFormat.formatResult(fold.toResult()));
        }
        SafeFileWriter.writeLinesAtomically(out, lines);
        return folds.size();
    }

    private static void readFile(Path input, boolean manifestMode,
            Map<String, ManifestFormat.CaseEntry> cases,
            Map<String, ManifestFormat.ResultFold> folds) throws IOException {
        if (!Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("input is not a regular file: " + input);
        }
        boolean sawHeader = false;
        long lineNo = 0L;
        try (BufferedReader reader = Files.newBufferedReader(input, StandardCharsets.UTF_8)) {
            String rawLine;
            while ((rawLine = reader.readLine()) != null) {
                lineNo++;
                String line = stripLeadingBom(rawLine, lineNo);
                if (!line.isBlank()) {
                    sawHeader = processRecordLine(line, lineNo, sawHeader, manifestMode, cases, folds);
                }
            }
        }
        if (!sawHeader) {
            throw new IllegalArgumentException("missing header in " + input);
        }
    }

    private static String stripLeadingBom(String rawLine, long lineNo) {
        return lineNo == 1L && rawLine.startsWith("\uFEFF") ? rawLine.substring(1) : rawLine;
    }

    private static boolean processRecordLine(String line, long lineNo, boolean sawHeader, boolean manifestMode,
            Map<String, ManifestFormat.CaseEntry> cases, Map<String, ManifestFormat.ResultFold> folds) {
        Map<String, Object> obj = parseJsonObject(line, lineNo);
        Object version = obj.get("format_version");
        if (!(version instanceof Long) || ((Long) version).longValue() != ManifestFormat.FORMAT_VERSION) {
            throw new IllegalArgumentException("missing or unsupported format_version at line " + lineNo);
        }
        String kind = requireString(obj, "kind", lineNo);
        if ("header".equals(kind)) {
            if (sawHeader) {
                throw new IllegalArgumentException("duplicate header at line " + lineNo);
            }
            return true;
        }
        if (!sawHeader) {
            throw new IllegalArgumentException("missing header before line " + lineNo);
        }
        dispatchRecord(kind, obj, lineNo, manifestMode, cases, folds);
        return true;
    }

    private static void dispatchRecord(String kind, Map<String, Object> obj, long lineNo, boolean manifestMode,
            Map<String, ManifestFormat.CaseEntry> cases, Map<String, ManifestFormat.ResultFold> folds) {
        if ("case".equals(kind)) {
            if (!manifestMode) {
                throw new IllegalArgumentException("case line found in results merge at line " + lineNo);
            }
            mergeCase(cases, obj, lineNo);
        } else if ("result".equals(kind)) {
            if (manifestMode) {
                throw new IllegalArgumentException("result line found in manifest merge at line " + lineNo);
            }
            mergeResult(folds, obj, lineNo);
        } else {
            throw new IllegalArgumentException("unknown record kind at line " + lineNo);
        }
    }

    private static void mergeCase(Map<String, ManifestFormat.CaseEntry> cases, Map<String, Object> obj, long lineNo) {
        String caseKind = ManifestFormat.normalizeCaseKind(requireString(obj, "case_kind", lineNo));
        String testRef = ManifestFormat.normalizeTestRef(requireString(obj, "test_ref", lineNo));
        String title = requireString(obj, "title", lineNo);
        String purpose = requireString(obj, "purpose", lineNo);
        String preconditions = optionalString(obj, "preconditions", lineNo);
        String steps = optionalString(obj, "steps", lineNo);
        String expectedResult = optionalString(obj, "expected_result", lineNo);
        String priority = optionalString(obj, "priority", lineNo);
        String framework = optionalString(obj, "framework", lineNo);
        String path = optionalString(obj, "path", lineNo);
        List<String> tags = optionalStringList(obj, "tags", lineNo);
        boolean disabled = optionalBoolean(obj, "disabled", lineNo);

        ManifestFormat.CaseEntry existing = cases.get(testRef);
        if (existing == null) {
            cases.put(testRef, new ManifestFormat.CaseEntry(
                    caseKind, testRef, title, purpose, preconditions, steps, expectedResult, priority,
                    framework, path, tags, disabled));
        } else {
            List<String> mergedTags = new ArrayList<>(existing.tags());
            mergedTags.addAll(tags);
            cases.put(testRef, new ManifestFormat.CaseEntry(
                    existing.caseKind(),
                    testRef,
                    existing.title(),
                    existing.purpose(),
                    existing.preconditions() != null ? existing.preconditions() : preconditions,
                    existing.steps() != null ? existing.steps() : steps,
                    existing.expectedResult() != null ? existing.expectedResult() : expectedResult,
                    existing.priority() != null ? existing.priority() : priority,
                    existing.framework() != null ? existing.framework() : framework,
                    existing.path() != null ? existing.path() : path,
                    mergedTags,
                    existing.disabled() || disabled));
        }
    }

    private static void mergeResult(Map<String, ManifestFormat.ResultFold> folds, Map<String, Object> obj,
            long lineNo) {
        String testRef = ManifestFormat.normalizeTestRef(requireString(obj, "test_ref", lineNo));
        String outcomeText = requireString(obj, "outcome", lineNo);
        ManifestFormat.Outcome outcome = parseOutcome(outcomeText, lineNo);
        boolean flaky = optionalBoolean(obj, "flaky", lineNo);
        if (flaky && outcome != ManifestFormat.Outcome.PASS) {
            throw new IllegalArgumentException("flaky requires PASS outcome at line " + lineNo);
        }
        Long attemptsRaw = optionalLong(obj, "attempts", lineNo);
        int attempts = attemptsRaw == null ? (flaky ? 2 : 1)
                : (int) Math.max(0L, Math.min(attemptsRaw.longValue(), 1000L));
        if (attempts < (flaky ? 2 : 1) || attempts > ManifestFormat.MAX_ATTEMPTS) {
            throw new IllegalArgumentException("attempts out of range at line " + lineNo);
        }
        Long durationMs = optionalLong(obj, "duration_ms", lineNo);
        if (durationMs != null && durationMs.longValue() < 0L) {
            throw new IllegalArgumentException("negative duration_ms at line " + lineNo);
        }
        String message = optionalString(obj, "message", lineNo);

        ManifestFormat.ResultFold fold = folds.get(testRef);
        if (fold == null) {
            fold = new ManifestFormat.ResultFold(testRef);
            folds.put(testRef, fold);
        }
        fold.addAggregated(outcome, flaky, attempts, durationMs, message);
    }

    private static ManifestFormat.Outcome parseOutcome(String raw, long lineNo) {
        for (ManifestFormat.Outcome o : ManifestFormat.Outcome.values()) {
            if (o.name().equals(raw)) {
                return o;
            }
        }
        throw new IllegalArgumentException("invalid outcome at line " + lineNo);
    }

    private static String requireString(Map<String, Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val instanceof String) {
            return (String) val;
        }
        throw new IllegalArgumentException("missing or invalid string field '" + field + "' at line " + lineNo);
    }

    private static String optionalString(Map<String, Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val == null) {
            return null;
        }
        if (val instanceof String) {
            return (String) val;
        }
        throw new IllegalArgumentException("invalid string field '" + field + "' at line " + lineNo);
    }

    private static boolean optionalBoolean(Map<String, Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val == null) {
            return false;
        }
        if (val instanceof Boolean) {
            return ((Boolean) val).booleanValue();
        }
        throw new IllegalArgumentException("invalid boolean field '" + field + "' at line " + lineNo);
    }

    private static Long optionalLong(Map<String, Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val == null) {
            return null;
        }
        if (val instanceof Long) {
            return (Long) val;
        }
        throw new IllegalArgumentException("invalid integer field '" + field + "' at line " + lineNo);
    }

    private static List<String> optionalStringList(Map<String, Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val == null) {
            return List.of();
        }
        if (!(val instanceof List<?>)) {
            throw new IllegalArgumentException("invalid array field '" + field + "' at line " + lineNo);
        }
        List<?> rawList = (List<?>) val;
        List<String> out = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            if (!(item instanceof String)) {
                throw new IllegalArgumentException("non-string element in '" + field + "' at line " + lineNo);
            }
            out.add((String) item);
        }
        return out;
    }

    /** Minimal strict RFC 8259 JSON object parser for flat/bounded manifest lines. */
    static Map<String, Object> parseJsonObject(String text, long lineNo) {
        JsonCursor cursor = new JsonCursor(text, lineNo);
        Map<String, Object> obj = cursor.readObject(0);
        cursor.skipWhitespace();
        if (!cursor.eof()) {
            throw new IllegalArgumentException("trailing content after JSON object at line " + lineNo);
        }
        return obj;
    }

    private static final class JsonCursor {
        private static final int MAX_DEPTH = 16;

        private final String s;
        private final long lineNo;
        private int pos;

        JsonCursor(String s, long lineNo) {
            this.s = s;
            this.lineNo = lineNo;
        }

        boolean eof() {
            return pos >= s.length();
        }

        void skipWhitespace() {
            while (pos < s.length() && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        Map<String, Object> readObject(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting too deep at line " + lineNo);
            }
            skipWhitespace();
            expect('{');
            Map<String, Object> map = new HashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = readString();
                if (FORBIDDEN_PROJECT_FIELDS.contains(key)) {
                    throw new IllegalArgumentException("forbidden project field at line " + lineNo);
                }
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("duplicate field '" + key + "' at line " + lineNo);
                }
                skipWhitespace();
                expect(':');
                Object val = readValue(depth + 1);
                map.put(key, val);
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                } else if (peek('}')) {
                    pos++;
                    return map;
                } else {
                    throw new IllegalArgumentException("malformed JSON object at line " + lineNo);
                }
            }
        }

        private Object readValue(int depth) {
            if (depth > MAX_DEPTH) {
                throw new IllegalArgumentException("JSON nesting too deep at line " + lineNo);
            }
            skipWhitespace();
            if (eof()) {
                throw new IllegalArgumentException("unexpected end of JSON at line " + lineNo);
            }
            char c = s.charAt(pos);
            if (c == '"') {
                return readString();
            }
            if (c == '{') {
                return readObject(depth);
            }
            if (c == '[') {
                return readArray(depth);
            }
            if (c == 't') {
                expectLiteral("true");
                return Boolean.TRUE;
            }
            if (c == 'f') {
                expectLiteral("false");
                return Boolean.FALSE;
            }
            if (c == 'n') {
                expectLiteral("null");
                return null;
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                return readNumber();
            }
            throw new IllegalArgumentException("unexpected JSON token at line " + lineNo);
        }

        private List<Object> readArray(int depth) {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(readValue(depth + 1));
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                } else if (peek(']')) {
                    pos++;
                    return list;
                } else {
                    throw new IllegalArgumentException("malformed JSON array at line " + lineNo);
                }
            }
        }

        private String readString() {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') {
                    return out.toString();
                }
                if (c == '\\') {
                    char decoded = readEscape();
                    if (Character.isHighSurrogate(decoded)) {
                        if (pos + 1 >= s.length() || s.charAt(pos) != '\\' || s.charAt(pos + 1) != 'u') {
                            throw new IllegalArgumentException("unpaired high surrogate escape at line " + lineNo);
                        }
                        pos += 2;
                        char low = readUnicodeEscape();
                        if (!Character.isLowSurrogate(low)) {
                            throw new IllegalArgumentException("unpaired high surrogate escape at line " + lineNo);
                        }
                        out.append(decoded).append(low);
                    } else if (Character.isLowSurrogate(decoded)) {
                        throw new IllegalArgumentException("unpaired low surrogate escape at line " + lineNo);
                    } else {
                        out.append(decoded);
                    }
                } else if (c < 0x20) {
                    throw new IllegalArgumentException("unescaped control character in string at line " + lineNo);
                } else if (Character.isSurrogate(c)) {
                    if (Character.isHighSurrogate(c) && pos < s.length() && Character.isLowSurrogate(s.charAt(pos))) {
                        out.append(c).append(s.charAt(pos++));
                    } else {
                        throw new IllegalArgumentException("unpaired surrogate character in string at line " + lineNo);
                    }
                } else {
                    out.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated JSON string at line " + lineNo);
        }

        private char readEscape() {
            if (pos >= s.length()) {
                throw new IllegalArgumentException("unterminated escape at line " + lineNo);
            }
            char esc = s.charAt(pos++);
            switch (esc) {
                case '"':
                case '\\':
                case '/':
                    return esc;
                case 'b':
                    return '\b';
                case 'f':
                    return '\f';
                case 'n':
                    return '\n';
                case 'r':
                    return '\r';
                case 't':
                    return '\t';
                case 'u':
                    return readUnicodeEscape();
                default:
                    throw new IllegalArgumentException("invalid escape character at line " + lineNo);
            }
        }

        private char readUnicodeEscape() {
            if (pos + 4 > s.length()) {
                throw new IllegalArgumentException("invalid unicode escape at line " + lineNo);
            }
            int codeUnit = 0;
            for (int i = 0; i < 4; i++) {
                int digit = hexDigit(s.charAt(pos + i));
                if (digit < 0) {
                    throw new IllegalArgumentException("invalid unicode escape at line " + lineNo);
                }
                codeUnit = (codeUnit << 4) | digit;
            }
            pos += 4;
            return (char) codeUnit;
        }

        private static int hexDigit(char c) {
            if (c >= '0' && c <= '9') {
                return c - '0';
            }
            if (c >= 'a' && c <= 'f') {
                return 10 + (c - 'a');
            }
            if (c >= 'A' && c <= 'F') {
                return 10 + (c - 'A');
            }
            return -1;
        }

        private Object readNumber() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= s.length()) {
                throw new IllegalArgumentException("invalid JSON number at line " + lineNo);
            }
            char firstDigit = s.charAt(pos);
            if (firstDigit == '0') {
                pos++;
                if (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    throw new IllegalArgumentException("leading zero in JSON number at line " + lineNo);
                }
            } else if (firstDigit >= '1' && firstDigit <= '9') {
                pos++;
                while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            } else {
                throw new IllegalArgumentException("invalid JSON number at line " + lineNo);
            }
            boolean fractionOrExp = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                fractionOrExp = true;
                pos++;
                if (pos >= s.length() || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw new IllegalArgumentException("invalid JSON number fraction at line " + lineNo);
                }
                while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                fractionOrExp = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= s.length() || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw new IllegalArgumentException("invalid JSON number exponent at line " + lineNo);
                }
                while (pos < s.length() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') {
                    pos++;
                }
            }
            String token = s.substring(start, pos);
            if (fractionOrExp) {
                double parsed;
                try {
                    parsed = Double.parseDouble(token);
                } catch (NumberFormatException invalid) {
                    throw new IllegalArgumentException("invalid JSON number at line " + lineNo, invalid);
                }
                if (!Double.isFinite(parsed)) {
                    throw new IllegalArgumentException("non-finite JSON number at line " + lineNo);
                }
                return Double.valueOf(parsed);
            }
            try {
                return Long.valueOf(token);
            } catch (NumberFormatException overflow) {
                return new java.math.BigInteger(token);
            }
        }

        private void expect(char expected) {
            if (eof() || s.charAt(pos) != expected) {
                throw new IllegalArgumentException("expected '" + expected + "' at line " + lineNo);
            }
            pos++;
        }

        private void expectLiteral(String literal) {
            if (!s.startsWith(literal, pos)) {
                throw new IllegalArgumentException("invalid literal at line " + lineNo);
            }
            pos += literal.length();
        }

        private boolean peek(char c) {
            return !eof() && s.charAt(pos) == c;
        }
    }
}
