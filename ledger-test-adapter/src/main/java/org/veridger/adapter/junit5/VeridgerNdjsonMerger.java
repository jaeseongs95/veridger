// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.adapter.junit5.RunResult.Outcome;
import org.veridger.adapter.junit5.StrictNdjson.JsonObject;

/**
 * Joins several files of the Veridger test manifest v3 into one, such as those of the forked JVMs of Maven Surefire or of
 * several Gradle test tasks. It uses the JDK alone.
 *
 * <p>In {@code manifest} mode a test that several files name is one test: a field that one file leaves out comes from another,
 * and the test is disabled only when every file says so. What contradicts (a number on two tests, a test with other numbers or
 * another kind) is refused with every problem. In {@code results} mode the results of one test case are results of runs of their
 * own: a file in which it failed is never joined with one in which it passed into a flaky pass. A part that several files name
 * is one part with the graver result.
 *
 * <p>The files have one suite, unless {@code --suite} names the one of the output. Files of several environments may be
 * joined: the header of the output then names none, and each part names its own.
 *
 * <p>Every input line is read with the rules of the server reader of the format ({@link StrictNdjson}). Another
 * {@code format_version}, a test or a number twice in one file and values that the server refuses are refused with the line
 * number; a value is never converted to another type, cleaned or clipped. Only the ledger IDs in a message, a path and a framework
 * are masked, as the server masks them when it reads the file. A joined result whose line is longer than the server reads is
 * refused, and so is an input whose path an output could not have, such as one below a link.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class VeridgerNdjsonMerger {

    public static final String DEFAULT_TOOL_NAME = "veridger-ndjson-merger";

    /** The longest {@code kind} or {@code outcome} token. */
    private static final int MAX_TOKEN = 16;

    /**
     * CLI entry point:
     * {@code --mode=<manifest|results> --out=<file> [--suite=<name>] [--tool=<name>] [--tool-version=<ver>]
     * <input-file>...}.
     */
    public static void main(String[] args) throws IOException {
        run(args);
    }

    /** Joins the files that the arguments name and returns the number of tests or results written. */
    public static int run(String[] args) throws IOException {
        String mode = null;
        String out = null;
        String suite = null;
        String tool = DEFAULT_TOOL_NAME;
        String toolVersion = ManifestFormat.DEFAULT_TOOL_VERSION;
        List<Path> inputs = new ArrayList<>();

        for (String arg : args) {
            if (arg.startsWith("--mode=")) {
                mode = arg.substring("--mode=".length());
            } else if (arg.startsWith("--out=")) {
                out = arg.substring("--out=".length());
            } else if (arg.startsWith("--suite=")) {
                suite = ManifestFormat.settingName(arg.substring("--suite=".length()), "suite");
            } else if (arg.startsWith("--tool=")) {
                tool = arg.substring("--tool=".length());
            } else if (arg.startsWith("--tool-version=")) {
                toolVersion = arg.substring("--tool-version=".length());
            } else if (arg.startsWith("--")) {
                throw new IllegalArgumentException("unknown option: " + arg);
            } else {
                inputs.add(SafeFileWriter.givenInput(arg));
            }
        }
        if (out == null || out.isBlank()) {
            throw new IllegalArgumentException("--out=<file> is required");
        }
        if (inputs.isEmpty()) {
            throw new IllegalArgumentException("at least one input NDJSON file is required");
        }
        if (!"manifest".equals(mode) && !"results".equals(mode)) {
            throw new IllegalArgumentException("--mode must be 'manifest' or 'results'");
        }
        Merge merge = new Merge("manifest".equals(mode));
        for (Path input : inputs) {
            readFile(input, merge);
        }
        String header = ManifestFormat.formatHeader(tool, toolVersion, suite == null ? merge.onlySuite() : suite,
                merge.commonVariant());
        List<String> lines = merge.lines();
        SafeFileWriter.writeLinesAtomically(out, ManifestFormat.file(header, lines));
        return lines.size();
    }

    /** What the files read so far hold. */
    @RequiredArgsConstructor
    private static final class Merge {

        private final boolean manifest;
        private final TestCollection tests = new TestCollection();
        private final Map<String, CaseResult> results = new LinkedHashMap<>();
        private final Set<String> suites = new LinkedHashSet<>();
        private final Set<@Nullable String> variants = new HashSet<>();

        String onlySuite() {
            if (suites.size() > 1) {
                throw new IllegalArgumentException("the files are of several suites, " + String.join(", ", suites)
                        + ": name the suite of the output with --suite=<name>");
            }
            return suites.iterator().next();
        }

        /** The environment of every file, or null when they differ or name none. */
        @Nullable String commonVariant() {
            return variants.size() == 1 ? variants.iterator().next() : null;
        }

        List<String> lines() {
            if (manifest) {
                tests.requireNoProblems(true);
                return tests.tests().stream().map(ManifestFormat::formatTest).toList();
            }
            String variant = commonVariant();
            return results.entrySet().stream().map(result -> resultLine(result.getKey(), result.getValue(), variant)).toList();
        }

        private static String resultLine(String caseId, CaseResult result, @Nullable String variant) {
            String line = ManifestFormat.formatResult(caseId, result, variant);
            if (ManifestText.utf8Length(line) > StrictNdjson.MAX_LINE_BYTES) {
                throw new IllegalArgumentException("the joined result of " + caseId + " is longer than "
                        + StrictNdjson.MAX_LINE_BYTES + " bytes");
            }
            return line;
        }
    }

    /** What one input file has shown so far. */
    private static final class FileState {

        private final Set<String> names = new HashSet<>();
        private final Set<String> caseIds = new HashSet<>();
        private boolean sawHeader;
        private @Nullable String variant;
        private int records;
    }

    private static void readFile(Path input, Merge merge) throws IOException {
        if (!Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("input is not a regular file: " + input);
        }
        FileState state = new FileState();
        try (InputStream in = Files.newInputStream(input, LinkOption.NOFOLLOW_LINKS)) {
            StrictNdjson.Lines lines = new StrictNdjson.Lines(in);
            for (String line = lines.next(); line != null; line = lines.next()) {
                if (!line.isBlank()) {
                    readRecord(line, lines.number(), state, merge);
                }
            }
        }
        if (!state.sawHeader) {
            throw new IllegalArgumentException("missing header in " + input);
        }
    }

    private static void readRecord(String line, long lineNo, FileState state, Merge merge) {
        Map<String, @Nullable Object> obj = StrictNdjson.parseJsonObject(line, lineNo);
        Object version = obj.get("format_version");
        if (!(version instanceof Long number) || number != ManifestFormat.FORMAT_VERSION) {
            throw new IllegalArgumentException("missing or unsupported format_version at line " + lineNo + ": this version reads "
                    + ManifestFormat.FORMAT_VERSION + ", which the adapters write from 18.0.0 on");
        }
        String kind = requireToken(obj, "kind", lineNo);
        if ("header".equals(kind)) {
            readHeader(obj, lineNo, state, merge);
            return;
        }
        if (!"test".equals(kind) && !"result".equals(kind)) {
            throw new IllegalArgumentException("unknown record kind at line " + lineNo);
        }
        if (!state.sawHeader) {
            throw new IllegalArgumentException("missing header before line " + lineNo);
        }
        if (++state.records > ManifestFormat.MAX_TESTS) {
            throw new IllegalArgumentException("more than " + ManifestFormat.MAX_TESTS + " records at line " + lineNo);
        }
        boolean testLine = "test".equals(kind);
        if (merge.manifest != testLine) {
            throw new IllegalArgumentException(kind + " line found in a merge of " + (merge.manifest ? "manifests" : "results")
                    + " at line " + lineNo);
        }
        if (merge.manifest) {
            merge.tests.add(readTest(obj, lineNo, state));
        } else {
            readResult(obj, lineNo, state, merge);
        }
    }

    private static void readHeader(Map<String, @Nullable Object> obj, long lineNo, FileState state, Merge merge) {
        if (state.sawHeader) {
            throw new IllegalArgumentException("duplicate header at line " + lineNo);
        }
        checkHeaderText(obj, "tool", lineNo);
        checkHeaderText(obj, "tool_version", lineNo);
        String suite = label(obj, "suite", lineNo);
        if (suite == null) {
            throw new IllegalArgumentException("missing field 'suite' at line " + lineNo);
        }
        merge.suites.add(suite);
        state.variant = label(obj, "variant", lineNo);
        merge.variants.add(state.variant);
        state.sawHeader = true;
    }

    private static void checkHeaderText(Map<String, @Nullable Object> obj, String field, long lineNo) {
        String raw = optionalString(obj, field, lineNo);
        String value = raw == null ? null
                : refusing(lineNo, () -> ManifestText.strict("field '" + field + "'", ManifestFormat.maskLedgerIds(raw)));
        if (value != null && ManifestText.length(value) > ManifestFormat.MAX_TOOL_CHARS) {
            throw new IllegalArgumentException("field '" + field + "' is longer than " + ManifestFormat.MAX_TOOL_CHARS
                    + " characters at line " + lineNo);
        }
    }

    /** The name of a suite or a variant, written exactly as the producers write it; null when the field is absent. */
    private static @Nullable String label(Map<String, @Nullable Object> obj, String field, long lineNo) {
        String raw = optionalString(obj, field, lineNo);
        if (raw != null && !Objects.equals(raw, refusing(lineNo, () -> ManifestFormat.settingName(raw, field)))) {
            throw new IllegalArgumentException("invalid field '" + field + "' at line " + lineNo);
        }
        return raw;
    }

    /** The name of a test or a part, which must be clean already; null when the field is absent. */
    private static @Nullable String cleanName(Map<String, @Nullable Object> obj, long lineNo) {
        String raw = optionalString(obj, "name", lineNo);
        if (raw != null && !Objects.equals(raw, ManifestFormat.displayName(raw))) {
            throw new IllegalArgumentException("field 'name' is not cleaned or is too long at line " + lineNo);
        }
        return raw;
    }

    private static TestEntry readTest(Map<String, @Nullable Object> obj, long lineNo, FileState state) {
        String name = cleanName(obj, lineNo);
        if (name == null) {
            throw new IllegalArgumentException("missing field 'name' at line " + lineNo);
        }
        if (!state.names.add(name)) {
            throw new IllegalArgumentException("a test name appears twice in one file at line " + lineNo);
        }
        String kind = requireString(obj, "case_kind", lineNo);
        List<String> caseIds = caseIdsOf(obj, lineNo);
        String framework = optionalString(obj, "framework", lineNo);
        String path = pathOf(obj, lineNo);
        boolean disabled = optionalBoolean(obj, "disabled", lineNo);
        return refusing(lineNo, () -> new TestEntry(name, kind, caseIds, framework, path, disabled));
    }

    private static void readResult(Map<String, @Nullable Object> obj, long lineNo, FileState state, Merge merge) {
        String caseId = requireString(obj, "case_id", lineNo);
        refusing(lineNo, () -> ManifestFormat.checkCaseIds(List.of(caseId)));
        if (!state.caseIds.add(caseId)) {
            throw new IllegalArgumentException("a case_id appears twice in one file at line " + lineNo);
        }
        if (merge.results.size() >= ManifestFormat.MAX_TESTS && !merge.results.containsKey(caseId)) {
            throw new IllegalArgumentException("the files hold results of more than " + ManifestFormat.MAX_TESTS + " test cases");
        }
        RunResult total = runResult(obj, lineNo, true);
        List<CaseResult.Part> parts = partsOf(obj, lineNo, state.variant);
        Long partCount = optionalLong(obj, "part_count", lineNo);
        CaseResult result;
        if (parts.isEmpty() && partCount == null) {
            result = CaseResult.single(state.variant, total);
        } else {
            if (parts.isEmpty() || partCount == null || partCount < parts.size() || partCount > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("'part_count' does not fit 'parts' at line " + lineNo);
            }
            if (parts.stream().anyMatch(part -> part.result().isGraverThan(total))) {
                throw new IllegalArgumentException("a part is graver than the result of its test case at line " + lineNo);
            }
            result = new CaseResult(total, partCount.intValue(), parts);
        }
        merge.results.merge(caseId, result, CaseResult::mergedWith);
    }

    /** The fields that a result and a part share; only a whole result has {@code attempts}, which a part does not know. */
    private static RunResult runResult(Map<String, @Nullable Object> obj, long lineNo, boolean whole) {
        Outcome outcome = parseOutcome(requireToken(obj, "outcome", lineNo), lineNo);
        boolean flaky = optionalBoolean(obj, "flaky", lineNo);
        if (flaky && outcome != Outcome.PASS) {
            throw new IllegalArgumentException("flaky requires PASS outcome at line " + lineNo);
        }
        int attempts = whole ? attemptsOf(obj, flaky, lineNo) : 1;
        Long durationMs = optionalLong(obj, "duration_ms", lineNo);
        if (durationMs != null && durationMs < 0L) {
            throw new IllegalArgumentException("negative duration_ms at line " + lineNo);
        }
        String message = optionalString(obj, "message", lineNo);
        return new RunResult(outcome, flaky, attempts, durationMs,
                message == null || message.isBlank() ? null : ManifestFormat.maskLedgerIds(message));
    }

    private static int attemptsOf(Map<String, @Nullable Object> obj, boolean flaky, long lineNo) {
        long least = flaky ? 2 : 1;
        long attempts = Objects.requireNonNullElse(optionalLong(obj, "attempts", lineNo), least);
        if (attempts < least || attempts > ManifestFormat.MAX_ATTEMPTS) {
            throw new IllegalArgumentException("attempts out of range at line " + lineNo);
        }
        return (int) attempts;
    }

    private static List<CaseResult.Part> partsOf(Map<String, @Nullable Object> obj, long lineNo, @Nullable String variant) {
        List<?> items = array(obj, "parts", lineNo);
        if (items.size() > ManifestFormat.MAX_PARTS) {
            throw new IllegalArgumentException("more than " + ManifestFormat.MAX_PARTS + " parts at line " + lineNo);
        }
        List<CaseResult.Part> parts = new ArrayList<>(items.size());
        Set<CaseResult.Key> seen = new HashSet<>();
        for (Object item : items) {
            if (!(item instanceof JsonObject(var fields))) {
                throw new IllegalArgumentException("a part is no object at line " + lineNo);
            }
            String own = label(fields, "variant", lineNo);
            CaseResult.Part part = new CaseResult.Part(own == null ? variant : own, cleanName(fields, lineNo),
                    runResult(fields, lineNo, false));
            if (!seen.add(part.key())) {
                throw new IllegalArgumentException("a part appears twice in one result at line " + lineNo);
            }
            parts.add(part);
        }
        return parts;
    }

    /** Runs {@code check}, naming the line in the refusal of a value. */
    private static <T extends @Nullable Object> T refusing(long lineNo, Supplier<T> check) {
        try {
            return check.get();
        } catch (IllegalArgumentException refused) {
            throw new IllegalArgumentException(refused.getMessage() + " at line " + lineNo, refused);
        }
    }

    /** The {@code path} of a test line with its ledger IDs masked, or null when it is absent or blank. */
    private static @Nullable String pathOf(Map<String, @Nullable Object> obj, long lineNo) {
        String raw = optionalString(obj, "path", lineNo);
        String text = refusing(lineNo, () -> ManifestText.strict("field 'path'", raw));
        String masked = text == null ? null : ManifestFormat.maskLedgerIds(text);
        if (masked != null && ManifestText.length(masked) > ManifestFormat.MAX_PATH_CHARS) {
            throw new IllegalArgumentException("field 'path' is longer than " + ManifestFormat.MAX_PATH_CHARS
                    + " characters at line " + lineNo);
        }
        return masked;
    }

    private static Outcome parseOutcome(String raw, long lineNo) {
        for (Outcome outcome : Outcome.values()) {
            if (Objects.equals(outcome.name(), raw)) {
                return outcome;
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
        String value = optionalString(obj, field, lineNo);
        if (value == null) {
            throw new IllegalArgumentException("missing field '" + field + "' at line " + lineNo);
        }
        return value;
    }

    private static @Nullable String optionalString(Map<String, @Nullable Object> obj, String field, long lineNo) {
        return optional(obj, field, String.class, lineNo);
    }

    private static boolean optionalBoolean(Map<String, @Nullable Object> obj, String field, long lineNo) {
        return Boolean.TRUE.equals(optional(obj, field, Boolean.class, lineNo));
    }

    private static @Nullable Long optionalLong(Map<String, @Nullable Object> obj, String field, long lineNo) {
        return optional(obj, field, Long.class, lineNo);
    }

    /** The value of a field, or null when it is absent; a value of another type is refused. */
    private static <T> @Nullable T optional(Map<String, @Nullable Object> obj, String field, Class<T> type, long lineNo) {
        Object value = obj.get(field);
        if (value == null) {
            return null;
        }
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException("invalid type of the field '" + field + "' at line " + lineNo);
        }
        return type.cast(value);
    }

    /** The numbers of a test line; none when the field is absent or empty. */
    private static List<String> caseIdsOf(Map<String, @Nullable Object> obj, long lineNo) {
        List<String> caseIds = new ArrayList<>();
        for (Object item : array(obj, "case_ids", lineNo)) {
            if (!(item instanceof String text)) {
                throw new IllegalArgumentException("non-string element in 'case_ids' at line " + lineNo);
            }
            caseIds.add(text);
        }
        return caseIds.isEmpty() ? caseIds : refusing(lineNo, () -> ManifestFormat.checkCaseIds(caseIds));
    }

    /** An array; none when the field is absent. */
    private static List<?> array(Map<String, @Nullable Object> obj, String field, long lineNo) {
        List<?> items = optional(obj, field, List.class, lineNo);
        return items == null ? List.of() : items;
    }
}
