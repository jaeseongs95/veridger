// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK merger for multiple Veridger test manifest v2 NDJSON files produced across forked JVM workers or build
 * sub-tasks (for example Maven Surefire multi-fork or Gradle parallel test tasks).
 *
 * <p>In {@code manifest} mode, deduplicates {@code test_ref} entries across files while filling missing optional QA
 * metadata, merging tags, and preserving {@code disabled=true}. In {@code results} mode, merges the results of one
 * {@code test_ref} from several files as results of distinct runs: a file that failed it is never folded with a file that
 * passed it into a flaky PASS (the retries of one run are already folded in its file, which keeps {@code flaky=true}).
 *
 * <p>Every input line is read with the rules of the server reader of the format: lines end at LF (a CR before it is
 * dropped), UTF-8 strictly, RFC 8259 JSON within the same bounds (line length, nesting, string, name and number length),
 * duplicate fields, project fields, unknown {@code format_version}, a {@code test_ref} twice in one file and values the
 * server refuses (a blank or overlong title, a control character in QA prose, an overlong path, a ledger ID in
 * {@code test_ref} or {@code tags}) are refused with the line number; a value is never converted to another type or
 * clipped.
 */
public final class VeridgerNdjsonMerger {

    public static final String DEFAULT_TOOL_NAME = "veridger-ndjson-merger";

    private static final Set<String> FORBIDDEN_PROJECT_FIELDS = Set.of(
            "project", "project_id", "projectId", "projectID");

    /** The longest line read, in bytes, as the server reads it. */
    static final int MAX_LINE_BYTES = 1024 * 1024;

    /** The deepest nesting of objects and arrays in one line, the line object included. */
    static final int MAX_JSON_DEPTH = 16;

    /** The longest string value, in chars. */
    static final int MAX_JSON_STRING = 64 * 1024;

    /** The longest field name, in chars. */
    static final int MAX_JSON_NAME = 256;

    /** The most digits of an integer, and the longest number with a fraction or an exponent. */
    static final int MAX_JSON_NUMBER = 40;

    /** The longest {@code kind} or {@code outcome} token. */
    private static final int MAX_TOKEN = 16;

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
            readFile(input, true, cases, null, null);
        }
        List<String> lines = new ArrayList<>(cases.size() + 1);
        lines.add(ManifestFormat.formatHeader(tool, toolVersion));
        for (ManifestFormat.CaseEntry entry : cases.values()) {
            lines.add(ManifestFormat.formatCase(entry));
        }
        SafeFileWriter.writeLinesAtomically(out, lines);
        return cases.size();
    }

    /** Merges multiple results v2 NDJSON files into one results file, each file as a run of its own. */
    public static int mergeResults(List<Path> inputs, String out, String tool, String toolVersion)
            throws IOException {
        Map<String, ManifestFormat.ResultFold> folds = new LinkedHashMap<>();
        for (int i = 0; i < inputs.size(); i++) {
            readFile(inputs.get(i), false, null, folds, "file-" + i);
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
            @Nullable Map<String, ManifestFormat.CaseEntry> cases,
            @Nullable Map<String, ManifestFormat.ResultFold> folds, @Nullable String fileBucket) throws IOException {
        if (!Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("input is not a regular file: " + input);
        }
        FileState state = new FileState(manifestMode, cases, folds, fileBucket);
        try (InputStream in = Files.newInputStream(input, LinkOption.NOFOLLOW_LINKS)) {
            Lines lines = new Lines(in);
            for (String line = lines.next(); line != null; line = lines.next()) {
                if (!line.isBlank()) {
                    processRecordLine(line, lines.number(), state);
                }
            }
            if (!state.sawHeader) {
                throw new IllegalArgumentException("missing header in " + input);
            }
        }
    }

    /** What one input file has shown so far. */
    private static final class FileState {
        final boolean manifestMode;
        final @Nullable Map<String, ManifestFormat.CaseEntry> cases;
        final @Nullable Map<String, ManifestFormat.ResultFold> folds;
        final @Nullable String fileBucket;
        final Set<String> refs = new HashSet<>();
        boolean sawHeader;
        int records;

        FileState(boolean manifestMode, @Nullable Map<String, ManifestFormat.CaseEntry> cases,
                @Nullable Map<String, ManifestFormat.ResultFold> folds, @Nullable String fileBucket) {
            this.manifestMode = manifestMode;
            this.cases = cases;
            this.folds = folds;
            this.fileBucket = fileBucket;
        }
    }

    private static void processRecordLine(String line, long lineNo, FileState state) {
        Map<String, @Nullable Object> obj = parseJsonObject(line, lineNo);
        Object version = obj.get("format_version");
        if (!(version instanceof Long number) || number != ManifestFormat.FORMAT_VERSION) {
            throw new IllegalArgumentException("missing or unsupported format_version at line " + lineNo);
        }
        String kind = requireToken(obj, "kind", lineNo);
        if ("header".equals(kind)) {
            if (state.sawHeader) {
                throw new IllegalArgumentException("duplicate header at line " + lineNo);
            }
            checkHeaderText(obj, "tool", lineNo);
            checkHeaderText(obj, "tool_version", lineNo);
            state.sawHeader = true;
            return;
        }
        if (!"case".equals(kind) && !"result".equals(kind)) {
            throw new IllegalArgumentException("unknown record kind at line " + lineNo);
        }
        if (!state.sawHeader) {
            throw new IllegalArgumentException("missing header before line " + lineNo);
        }
        if (++state.records > ManifestFormat.MAX_CASES) {
            throw new IllegalArgumentException("more than " + ManifestFormat.MAX_CASES + " records at line " + lineNo);
        }
        if ("case".equals(kind)) {
            if (!state.manifestMode) {
                throw new IllegalArgumentException("case line found in results merge at line " + lineNo);
            }
            mergeCase(state, obj, lineNo);
        } else {
            if (state.manifestMode) {
                throw new IllegalArgumentException("result line found in manifest merge at line " + lineNo);
            }
            mergeResult(state, obj, lineNo);
        }
    }

    private static void checkHeaderText(Map<String, @Nullable Object> obj, String field, long lineNo) {
        String value = optionalString(obj, field, lineNo);
        if (value == null || value.isBlank()) {
            return;
        }
        String masked = ManifestFormat.maskLedgerIdsNonNull(value.strip());
        if (masked.codePointCount(0, masked.length()) > ManifestFormat.MAX_TOOL_CHARS) {
            throw new IllegalArgumentException("field '" + field + "' is longer than " + ManifestFormat.MAX_TOOL_CHARS
                    + " characters at line " + lineNo);
        }
    }

    private static void mergeCase(FileState state, Map<String, @Nullable Object> obj, long lineNo) {
        Map<String, ManifestFormat.CaseEntry> cases = Objects.requireNonNull(state.cases, "cases");
        String rawKind = requireString(obj, "case_kind", lineNo);
        String caseKind = refusing(lineNo, () -> ManifestFormat.normalizeCaseKind(rawKind));
        String rawRef = requireString(obj, "test_ref", lineNo);
        String testRef = refusing(lineNo, () -> ManifestFormat.normalizeTestRef(rawRef));
        if (!state.refs.add(testRef)) {
            throw new IllegalArgumentException("test_ref appears twice in one file at line " + lineNo);
        }
        String title = singleLine(requireString(obj, "title", lineNo), "title", ManifestFormat.MAX_TITLE_CHARS, lineNo);
        if (title == null) {
            throw new IllegalArgumentException("blank field 'title' at line " + lineNo);
        }
        String purpose = multiLine(requireString(obj, "purpose", lineNo), "purpose", ManifestFormat.MAX_PURPOSE_CHARS,
                lineNo);
        if (purpose == null) {
            throw new IllegalArgumentException("blank field 'purpose' at line " + lineNo);
        }
        String preconditions = multiLine(optionalString(obj, "preconditions", lineNo), "preconditions",
                ManifestFormat.MAX_PRECONDITIONS_CHARS, lineNo);
        String steps = multiLine(optionalString(obj, "steps", lineNo), "steps", ManifestFormat.MAX_STEPS_CHARS, lineNo);
        String expectedResult = multiLine(optionalString(obj, "expected_result", lineNo), "expected_result",
                ManifestFormat.MAX_EXPECTED_RESULT_CHARS, lineNo);
        String priority = optionalString(obj, "priority", lineNo);
        String framework = optionalString(obj, "framework", lineNo);
        String path = optionalString(obj, "path", lineNo);
        checkPath(path, lineNo);
        List<String> tags = tagsOf(obj, lineNo);
        boolean disabled = optionalBoolean(obj, "disabled", lineNo);

        ManifestFormat.CaseEntry existing = cases.get(testRef);
        if (existing == null) {
            cases.put(testRef, refusing(lineNo, () -> new ManifestFormat.CaseEntry(
                    caseKind, testRef, title, purpose, preconditions, steps, expectedResult, priority,
                    framework, path, tags, disabled)));
        } else {
            List<String> mergedTags = new ArrayList<>(existing.tags());
            mergedTags.addAll(tags);
            cases.put(testRef, refusing(lineNo, () -> new ManifestFormat.CaseEntry(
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
                    existing.disabled() || disabled)));
        }
    }

    private static void mergeResult(FileState state, Map<String, @Nullable Object> obj, long lineNo) {
        Map<String, ManifestFormat.ResultFold> folds = Objects.requireNonNull(state.folds, "folds");
        String caseId = optionalString(obj, "case_id", lineNo);
        if (caseId != null && !caseId.isBlank()) {
            throw new IllegalArgumentException("a result named by case_id cannot be merged by test_ref at line " + lineNo);
        }
        String rawRef = requireString(obj, "test_ref", lineNo);
        String testRef = refusing(lineNo, () -> ManifestFormat.normalizeTestRef(rawRef));
        if (!state.refs.add(testRef)) {
            throw new IllegalArgumentException("test_ref appears twice in one file at line " + lineNo);
        }
        ManifestFormat.Outcome outcome = parseOutcome(requireToken(obj, "outcome", lineNo), lineNo);
        boolean flaky = optionalBoolean(obj, "flaky", lineNo);
        if (flaky && outcome != ManifestFormat.Outcome.PASS) {
            throw new IllegalArgumentException("flaky requires PASS outcome at line " + lineNo);
        }
        Long attemptsRaw = optionalLong(obj, "attempts", lineNo);
        int attempts = attemptsRaw == null ? (flaky ? 2 : 1)
                : (int) Math.clamp(attemptsRaw, 0L, 1000L);
        if (attempts < (flaky ? 2 : 1) || attempts > ManifestFormat.MAX_ATTEMPTS) {
            throw new IllegalArgumentException("attempts out of range at line " + lineNo);
        }
        Long durationMs = optionalLong(obj, "duration_ms", lineNo);
        if (durationMs != null && durationMs < 0L) {
            throw new IllegalArgumentException("negative duration_ms at line " + lineNo);
        }
        String message = optionalString(obj, "message", lineNo);

        ManifestFormat.ResultFold fold = folds.get(testRef);
        if (fold == null) {
            fold = new ManifestFormat.ResultFold(testRef);
            folds.put(testRef, fold);
        }
        fold.addAggregatedInvocation(state.fileBucket, outcome, flaky, attempts, durationMs, message);
    }

    /** Runs {@code check}, naming the line in the refusal of a value. */
    private static <T> T refusing(long lineNo, Supplier<T> check) {
        try {
            return check.get();
        } catch (IllegalArgumentException refused) {
            throw new IllegalArgumentException(refused.getMessage() + " at line " + lineNo, refused);
        }
    }

    /**
     * A single-line QA text as it is, or null when blank; refused when the adapter would have to change it to write it
     * (a line break, a tab or a control character, more than {@code max} code points), as the server refuses it.
     */
    private static @Nullable String singleLine(@Nullable String raw, String field, int max, long lineNo) {
        if (raw == null) {
            return null;
        }
        String asGiven = ManifestFormat.stripEdges(Normalizer.normalize(raw, Normalizer.Form.NFC));
        String written = ManifestFormat.sanitizeQaSingleLine(raw, max);
        if (written == null && asGiven.isEmpty()) {
            return null;
        }
        if (!Objects.equals(written, asGiven)) {
            throw new IllegalArgumentException("field '" + field + "' holds a line break, a control character or more than "
                    + max + " characters at line " + lineNo);
        }
        return written;
    }

    /** A multi-line QA text as it is (line ends as LF), or null when blank; refused as {@link #singleLine} is. */
    private static @Nullable String multiLine(@Nullable String raw, String field, int max, long lineNo) {
        if (raw == null) {
            return null;
        }
        String asGiven = ManifestFormat.stripEdges(Normalizer.normalize(raw.replace("\r\n", "\n").replace('\r', '\n'), Normalizer.Form.NFC));
        String written = ManifestFormat.sanitizeQaMultiLine(raw, max);
        if (written == null && asGiven.isEmpty()) {
            return null;
        }
        if (!Objects.equals(written, asGiven)) {
            throw new IllegalArgumentException("field '" + field + "' holds a control character or more than " + max
                    + " characters at line " + lineNo);
        }
        return written;
    }

    private static void checkPath(@Nullable String path, long lineNo) {
        if (path == null || path.isBlank()) {
            return;
        }
        String masked = ManifestFormat.maskLedgerIdsNonNull(path.strip());
        if (masked.codePointCount(0, masked.length()) > ManifestFormat.MAX_PATH_CHARS) {
            throw new IllegalArgumentException("field 'path' is longer than " + ManifestFormat.MAX_PATH_CHARS
                    + " characters at line " + lineNo);
        }
    }

    private static ManifestFormat.Outcome parseOutcome(String raw, long lineNo) {
        for (ManifestFormat.Outcome o : ManifestFormat.Outcome.values()) {
            if (o.name().equals(raw)) {
                return o;
            }
        }
        throw new IllegalArgumentException("invalid outcome at line " + lineNo);
    }

    /** A required short token: a string, not blank, at most {@value #MAX_TOKEN} chars. */
    private static String requireToken(Map<String, @Nullable Object> obj, String field, long lineNo) {
        String value = requireString(obj, field, lineNo);
        if (value.isBlank() || value.length() > MAX_TOKEN) {
            throw new IllegalArgumentException("invalid token field '" + field + "' at line " + lineNo);
        }
        return value;
    }

    private static String requireString(Map<String, @Nullable Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val instanceof String text) {
            return text;
        }
        throw new IllegalArgumentException("missing or invalid string field '" + field + "' at line " + lineNo);
    }

    private static @Nullable String optionalString(Map<String, @Nullable Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val == null) {
            return null;
        }
        if (val instanceof String text) {
            return text;
        }
        throw new IllegalArgumentException("invalid string field '" + field + "' at line " + lineNo);
    }

    private static boolean optionalBoolean(Map<String, @Nullable Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val == null) {
            return false;
        }
        if (val instanceof Boolean flag) {
            return flag;
        }
        throw new IllegalArgumentException("invalid boolean field '" + field + "' at line " + lineNo);
    }

    private static @Nullable Long optionalLong(Map<String, @Nullable Object> obj, String field, long lineNo) {
        Object val = obj.get(field);
        if (val == null) {
            return null;
        }
        if (val instanceof Long number) {
            return number;
        }
        throw new IllegalArgumentException("invalid integer field '" + field + "' at line " + lineNo);
    }

    /** The {@code tags} of a case line: none when the field is absent; at most the server's count, only non-blank strings. */
    private static List<String> tagsOf(Map<String, @Nullable Object> obj, long lineNo) {
        String field = "tags";
        Object val = obj.get(field);
        if (val == null) {
            return List.of();
        }
        if (!(val instanceof List<?> rawList)) {
            throw new IllegalArgumentException("invalid array field '" + field + "' at line " + lineNo);
        }
        if (rawList.size() > ManifestFormat.MAX_TAG_COUNT) {
            throw new IllegalArgumentException("more than " + ManifestFormat.MAX_TAG_COUNT + " tags at line " + lineNo);
        }
        List<String> out = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            if (!(item instanceof String tag) || tag.isBlank()) {
                throw new IllegalArgumentException("blank or non-string element in '" + field + "' at line " + lineNo);
            }
            out.add(tag);
        }
        return out;
    }

    /** Strict RFC 8259 JSON object parser for one manifest line, within the bounds of the server reader. */
    static Map<String, @Nullable Object> parseJsonObject(String text, long lineNo) {
        JsonCursor cursor = new JsonCursor(text, lineNo);
        cursor.skipWhitespace();
        Map<String, @Nullable Object> obj = cursor.readObject(1);
        cursor.skipWhitespace();
        if (!cursor.eof()) {
            throw new IllegalArgumentException("trailing content after JSON object at line " + lineNo);
        }
        return obj;
    }

    /** The lines of a file as the server reads them: split at LF, one CR before it dropped, strict UTF-8, bounded. */
    private static final class Lines {
        private final InputStream in;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(256);
        private final CharsetDecoder utf8 = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
        private long number;
        private boolean eof;

        Lines(InputStream in) {
            this.in = in;
        }

        long number() {
            return number;
        }

        @Nullable String next() throws IOException {
            if (eof) {
                return null;
            }
            buffer.reset();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') {
                    number++;
                    return decode();
                }
                if (buffer.size() >= MAX_LINE_BYTES) {
                    throw new IllegalArgumentException("line longer than " + MAX_LINE_BYTES + " bytes at line " + (number + 1));
                }
                buffer.write(b);
            }
            eof = true;
            if (buffer.size() == 0) {
                return null;
            }
            number++;
            return decode();
        }

        private String decode() {
            byte[] bytes = buffer.toByteArray();
            int length = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
            String decoded;
            try {
                utf8.reset();
                decoded = utf8.decode(ByteBuffer.wrap(bytes, 0, length)).toString();
            } catch (CharacterCodingException notUtf8) {
                throw new IllegalArgumentException("malformed UTF-8 at line " + number, notUtf8);
            }
            return number == 1 && decoded.startsWith("\uFEFF") ? decoded.substring(1) : decoded;
        }
    }

    private static final class JsonCursor {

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

        /** Skips the four whitespace characters of RFC 8259: space, tab, line feed and carriage return. */
        void skipWhitespace() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                pos++;
            }
        }

        /** An object at nesting {@code depth} (the line object is 1); its project fields are refused at the top only. */
        Map<String, @Nullable Object> readObject(int depth) {
            if (depth > MAX_JSON_DEPTH) {
                throw new IllegalArgumentException("JSON nesting too deep at line " + lineNo);
            }
            expect('{');
            Map<String, @Nullable Object> map = new HashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                String key = readString(MAX_JSON_NAME);
                if (depth == 1 && FORBIDDEN_PROJECT_FIELDS.contains(key)) {
                    throw new IllegalArgumentException("forbidden project field at line " + lineNo);
                }
                if (map.containsKey(key)) {
                    throw new IllegalArgumentException("duplicate field '" + key + "' at line " + lineNo);
                }
                skipWhitespace();
                expect(':');
                Object val = readValue(depth);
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

        /** A value inside a container at nesting {@code depth}. */
        private @Nullable Object readValue(int depth) {
            skipWhitespace();
            if (eof()) {
                throw new IllegalArgumentException("unexpected end of JSON at line " + lineNo);
            }
            char c = s.charAt(pos);
            if (c == '"') {
                return readString(MAX_JSON_STRING);
            }
            if (c == '{') {
                return readObject(depth + 1);
            }
            if (c == '[') {
                return readArray(depth + 1);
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

        private List<@Nullable Object> readArray(int depth) {
            if (depth > MAX_JSON_DEPTH) {
                throw new IllegalArgumentException("JSON nesting too deep at line " + lineNo);
            }
            expect('[');
            List<@Nullable Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(readValue(depth));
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

        private String readString(int maxLength) {
            expect('"');
            StringBuilder out = new StringBuilder();
            while (pos < s.length()) {
                if (out.length() > maxLength) {
                    throw new IllegalArgumentException("JSON string longer than " + maxLength + " at line " + lineNo);
                }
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
            return switch (esc) {
                case '"', '\\', '/' -> esc;
                case 'b' -> '\b';
                case 'f' -> '\f';
                case 'n' -> '\n';
                case 'r' -> '\r';
                case 't' -> '\t';
                case 'u' -> readUnicodeEscape();
                default -> throw new IllegalArgumentException("invalid escape character at line " + lineNo);
            };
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

        /**
         * A number: a {@link Long} when the integer fits, a {@link BigInteger} for a longer one (a type that no field of the
         * format takes) and a {@link Double} with a fraction or an exponent. An integer of more than
         * {@value #MAX_JSON_NUMBER} digits, or a longer number with a fraction or an exponent, is refused.
         */
        private Object readNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') {
                pos++;
            }
            if (pos >= s.length()) {
                throw new IllegalArgumentException("invalid JSON number at line " + lineNo);
            }
            int digitsStart = pos;
            char firstDigit = s.charAt(pos);
            if (firstDigit == '0') {
                pos++;
                if (pos < s.length() && isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("leading zero in JSON number at line " + lineNo);
                }
            } else if (firstDigit >= '1' && firstDigit <= '9') {
                skipDigits();
            } else {
                throw new IllegalArgumentException("invalid JSON number at line " + lineNo);
            }
            int integerDigits = pos - digitsStart;
            boolean fractionOrExp = false;
            if (pos < s.length() && s.charAt(pos) == '.') {
                fractionOrExp = true;
                pos++;
                if (pos >= s.length() || !isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("invalid JSON number fraction at line " + lineNo);
                }
                skipDigits();
            }
            if (pos < s.length() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                fractionOrExp = true;
                pos++;
                if (pos < s.length() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) {
                    pos++;
                }
                if (pos >= s.length() || !isDigit(s.charAt(pos))) {
                    throw new IllegalArgumentException("invalid JSON number exponent at line " + lineNo);
                }
                skipDigits();
            }
            String token = s.substring(start, pos);
            if (fractionOrExp) {
                if (token.length() > MAX_JSON_NUMBER) {
                    throw new IllegalArgumentException("JSON number longer than " + MAX_JSON_NUMBER + " at line " + lineNo);
                }
                return Double.parseDouble(token);
            }
            if (integerDigits > MAX_JSON_NUMBER) {
                throw new IllegalArgumentException("JSON integer of more than " + MAX_JSON_NUMBER + " digits at line "
                        + lineNo);
            }
            BigInteger value = new BigInteger(token);
            return value.bitLength() < Long.SIZE ? (Object) value.longValue() : value;
        }

        private void skipDigits() {
            while (pos < s.length() && isDigit(s.charAt(pos))) {
                pos++;
            }
        }

        private static boolean isDigit(char c) {
            return c >= '0' && c <= '9';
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
