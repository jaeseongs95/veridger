// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The Veridger test manifest of format version 3 as this module writes it: the checks of test case numbers, kinds and suites,
 * the cleaning of names, paths and messages, and the lines themselves. It uses the JDK alone and no network. The file
 * {@code adapters/contract/manifest-vectors.json} holds every rule by example, and every producer and reader is tested with it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ManifestFormat {

    /** The format version on every line. */
    public static final int FORMAT_VERSION = 3;

    /** The tool version in the header when none is configured. */
    public static final String DEFAULT_TOOL_VERSION = "18.0.0";

    /** The most bytes of the name of a test or a part in UTF-8. */
    public static final int MAX_NAME_BYTES = 512;

    /** The most characters of the fields {@code tool} and {@code tool_version}. */
    public static final int MAX_TOOL_CHARS = 100;

    /** The most characters of a framework name. */
    public static final int MAX_FRAMEWORK_CHARS = 32;

    /** The most characters of the name of a suite or a variant. */
    public static final int MAX_SUITE_CHARS = 64;

    /** The most characters of a source path; a longer one is left out. */
    public static final int MAX_PATH_CHARS = 1000;

    /** The most test case numbers of one test. */
    public static final int MAX_CASE_IDS = 100;

    /** The most characters of the message of a result. */
    public static final int MAX_MESSAGE_CHARS = 2000;

    /**
     * The most characters of the message of a part. With at most {@link #MAX_PARTS} parts, whose names are at most
     * {@link #MAX_NAME_BYTES} long, a result line stays below the 1 MiB that the server reads.
     */
    public static final int MAX_PART_MESSAGE_CHARS = 500;

    /** The most parts that a result line lists. */
    public static final int MAX_PARTS = 200;

    /** The most attempts that are counted for one result. */
    public static final int MAX_ATTEMPTS = 100;

    /** The most test lines or result lines of one file, and the most test case numbers that its tests link in all. */
    public static final int MAX_TESTS = 100_000;

    /** The name of a test or a part whose own name has no visible character. */
    static final String UNNAMED_TEST = "(unnamed test)";

    private static final String EXAMPLE = "such as \"SHOP-TC-UNIT-0001\"";

    private static final Pattern LEDGER_ID = Pattern.compile(
            "(?<![A-Za-z0-9])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])");

    /** The number of a test case, as the server issues it; the group is its kind. */
    private static final Pattern CASE_ID = Pattern.compile("[A-Z][A-Z0-9_]{0,31}-TC-([A-Z][A-Z0-9_]{0,31})-[0-9]{4,18}");

    private static final Pattern KIND = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    private static final Pattern FRAMEWORK_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,31}");

    private static final Pattern SUITE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    /** An escape sequence of a terminal: one that sets a color or the like, or one with a text of its own, such as a link or a title. */
    private static final Pattern ANSI_ESCAPE =
            Pattern.compile("\u001B(?:\\[[0-?]{0,32}[ -/]{0,8}[@-~]|\\][^\u0007\u001B]*+(?:\u0007|\u001B\\\\))");

    /**
     * The numbers of the test cases that a test declares, checked: at least one, each exactly as the server issued it, and none
     * twice.
     *
     * @throws IllegalArgumentException saying what is wrong with them
     */
    public static List<String> checkCaseIds(List<String> raw) {
        if (raw.isEmpty()) {
            throw new IllegalArgumentException("@VeridgerCase needs at least one test case number, " + EXAMPLE);
        }
        if (raw.size() > MAX_CASE_IDS) {
            throw new IllegalArgumentException("@VeridgerCase takes at most " + MAX_CASE_IDS + " test case numbers");
        }
        Set<String> seen = new HashSet<>();
        for (String caseId : raw) {
            if (!CASE_ID.matcher(caseId).matches()) {
                throw new IllegalArgumentException(quoted(caseId) + " is no test case number, " + EXAMPLE);
            }
            if (!seen.add(caseId)) {
                throw new IllegalArgumentException("the number " + caseId + " is written twice");
            }
        }
        return List.copyOf(raw);
    }

    /** The kind in a checked test case number. */
    public static String kindOfCaseId(String caseId) {
        Matcher matcher = CASE_ID.matcher(caseId);
        if (!matcher.matches()) {
            throw new IllegalArgumentException(quoted(caseId) + " is no test case number, " + EXAMPLE);
        }
        return matcher.group(1);
    }

    /**
     * The kind that a test class states, checked and taken exactly as written.
     *
     * @throws IllegalArgumentException when it is no code of a kind
     */
    public static String checkKind(String raw) {
        if (!KIND.matcher(raw).matches()) {
            throw new IllegalArgumentException(quoted(raw) + " is no code of a test case kind, such as \"UNIT\"");
        }
        return raw;
    }

    /**
     * The name of a suite or a variant that a person set, or null for a blank one.
     *
     * @param what {@code suite} or {@code variant}, for the refusal
     * @throws IllegalArgumentException when the name has another form
     */
    public static @Nullable String settingName(@Nullable String raw, String what) {
        String text = raw == null ? "" : raw.strip();
        if (text.isEmpty()) {
            return null;
        }
        if (!SUITE_NAME.matcher(text).matches()) {
            throw new IllegalArgumentException("invalid " + what + " name " + quoted(text)
                    + ": letters, digits, '.', '_' and '-', at most " + MAX_SUITE_CHARS + ", starting with a letter or a digit");
        }
        return text;
    }

    /** The framework name that a build sets, checked; null when it is blank. */
    public static @Nullable String sanitizeFramework(@Nullable String raw) {
        String text = raw == null ? "" : raw.strip();
        if (text.isEmpty()) {
            return null;
        }
        String masked = maskLedgerIds(text);
        if (!FRAMEWORK_NAME.matcher(masked).matches()) {
            throw new IllegalArgumentException("invalid framework name");
        }
        return masked;
    }

    /**
     * The framework of a test as the server takes it: any text of one line, with ledger IDs masked; a control character or more
     * than {@value #MAX_FRAMEWORK_CHARS} characters are refused.
     */
    static @Nullable String frameworkLabel(@Nullable String raw) {
        String text = ManifestText.strict("framework", raw);
        if (text == null) {
            return null;
        }
        String masked = maskLedgerIds(text);
        if (ManifestText.length(masked) > MAX_FRAMEWORK_CHARS) {
            throw new IllegalArgumentException("framework is longer than " + MAX_FRAMEWORK_CHARS + " characters");
        }
        return masked;
    }

    /**
     * The name of a test or a part as the manifest holds it. A name is there to be read and to tell two tests apart, so whatever
     * it holds, it never costs the file of the whole run: line breaks and tabs become spaces, characters that a name may not
     * hold are dropped, and a name of more than {@value #MAX_NAME_BYTES} bytes keeps its start and ends with {@code ~} and the
     * first 16 hexadecimal digits of the SHA-256 of the whole, so that two long names stay two. Nothing is trimmed after the
     * cut, as the server does not.
     */
    public static String displayName(@Nullable String raw) {
        String name = Objects.requireNonNullElse(ManifestText.cleaned(raw), UNNAMED_TEST);
        if (ManifestText.utf8Length(name) <= MAX_NAME_BYTES) {
            return name;
        }
        String digest = "~" + HexFormat.of().formatHex(sha256(name), 0, 8);
        return ManifestText.clipUtf8(name, MAX_NAME_BYTES - digest.length()) + digest;
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("every Java platform has SHA-256", missing);
        }
    }

    /** The path of a source file as a producer writes it: {@link #pathText} with {@code /} and without a leading {@code ./}. */
    public static @Nullable String sanitizePath(@Nullable String raw) {
        String cleaned = ManifestText.cleaned(raw);
        if (cleaned == null) {
            return null;
        }
        String normalized = cleaned.replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return pathText(normalized);
    }

    /** A path with its separators as they are, on one line and with ledger IDs masked; null when it is blank or too long. */
    static @Nullable String pathText(@Nullable String raw) {
        String cleaned = ManifestText.cleaned(raw);
        String masked = cleaned == null ? null : maskLedgerIds(cleaned);
        return masked == null || ManifestText.length(masked) > MAX_PATH_CHARS ? null : masked;
    }

    /**
     * The message of a result: the first line that is not blank (never a stack trace), without terminal escape sequences and
     * characters that a message may not hold, with ledger IDs masked and clipped to {@value #MAX_MESSAGE_CHARS} characters.
     */
    static @Nullable String sanitizeMessage(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String first = firstNonBlankLine(ANSI_ESCAPE.matcher(raw).replaceAll(""));
        return first == null ? null : sanitizeFreeText(first, MAX_MESSAGE_CHARS);
    }

    private static @Nullable String sanitizeFreeText(@Nullable String raw, int maxCodePoints) {
        if (raw == null) {
            return null;
        }
        String cleaned = ManifestText.stripEdges(ManifestText.withoutDisallowed(maskLedgerIds(raw)));
        return cleaned.isEmpty() ? null : ManifestText.clip(cleaned, maxCodePoints);
    }

    private static @Nullable String firstNonBlankLine(String text) {
        // a message starts within a few lines: the lines of a long output are not all looked at
        return text.lines().limit(64).map(String::strip).filter(line -> !line.isEmpty()).findFirst().orElse(null);
    }

    /** The text with every ledger ID replaced by {@code [id]}. */
    static String maskLedgerIds(String text) {
        return LEDGER_ID.matcher(text).replaceAll("[id]");
    }

    /** The first line of every file: the tool, the suite and, when one is set, the variant of the run. */
    public static String formatHeader(@Nullable String tool, @Nullable String toolVersion, String suite,
            @Nullable String variant) {
        StringBuilder line = startOfLine("header");
        appendText(line, "tool", sanitizeFreeText(tool, MAX_TOOL_CHARS));
        appendText(line, "tool_version", sanitizeFreeText(toolVersion, MAX_TOOL_CHARS));
        appendText(line, "suite", suite);
        appendText(line, "variant", variant);
        return line.append('}').toString();
    }

    /**
     * The line of a test.
     *
     * @throws IllegalArgumentException when the test has no kind; {@link TestCollection} tells it before
     */
    public static String formatTest(TestEntry test) {
        String kind = test.caseKind();
        if (kind == null) {
            throw new IllegalArgumentException(test.name() + " has no kind");
        }
        StringBuilder line = startOfLine("test");
        appendText(line, "name", test.name());
        appendText(line, "case_kind", kind);
        line.append(",\"case_ids\":[");
        for (int i = 0; i < test.caseIds().size(); i++) {
            line.append(i == 0 ? "" : ",");
            appendJsonString(line, test.caseIds().get(i));
        }
        line.append(']');
        appendText(line, "framework", test.framework());
        appendText(line, "path", test.path());
        if (test.disabled()) {
            line.append(",\"disabled\":true");
        }
        return line.append('}').toString();
    }

    /** The lines of a file: the header, then the others. */
    static List<String> file(String header, List<String> lines) {
        List<String> all = new ArrayList<>(lines.size() + 1);
        all.add(header);
        all.addAll(lines);
        return all;
    }

    /**
     * The line of the result of one test case. The parts are listed when there are several, or when the only one is of another
     * environment than {@code headerVariant}, the one that the header of the file names.
     */
    static String formatResult(String caseId, CaseResult result, @Nullable String headerVariant) {
        return formatResult(caseId, result, headerVariant,
                result.partCount() > 1 || !Objects.equals(result.parts().getFirst().variant(), headerVariant));
    }

    /**
     * The line of a result in the file of one JVM of a run that several share. It lists the only part of a test case as well: the
     * others may be in the files of the other JVMs, and only the name tells them apart when the files are joined.
     */
    static String formatResultOfOneJvm(String caseId, CaseResult result) {
        return formatResult(caseId, result, null, true);
    }

    private static String formatResult(String caseId, CaseResult result, @Nullable String headerVariant, boolean listsParts) {
        StringBuilder line = startOfLine("result");
        appendText(line, "case_id", caseId);
        appendText(line, "outcome", result.total().outcome().name());
        if (result.total().flaky()) {
            line.append(",\"flaky\":true");
        }
        if (result.total().attempts() != 1) {
            line.append(",\"attempts\":").append(result.total().attempts());
        }
        appendMeasures(line, result.total());
        if (listsParts) {
            line.append(",\"part_count\":").append(result.partCount()).append(",\"parts\":[");
            for (int i = 0; i < result.parts().size(); i++) {
                line.append(i == 0 ? "" : ",");
                appendPart(line, result.parts().get(i), headerVariant);
            }
            line.append(']');
        }
        return line.append('}').toString();
    }

    private static void appendPart(StringBuilder line, CaseResult.Part part, @Nullable String headerVariant) {
        int start = line.length();
        appendText(line, "variant", Objects.equals(part.variant(), headerVariant) ? null : part.variant());
        appendText(line, "name", part.name());
        appendText(line, "outcome", part.result().outcome().name());
        // each field starts with a comma, and the first one of an object starts with the brace instead
        line.setCharAt(start, '{');
        if (part.result().flaky()) {
            line.append(",\"flaky\":true");
        }
        appendMeasures(line, part.result());
        line.append('}');
    }

    private static void appendMeasures(StringBuilder line, RunResult result) {
        if (result.durationMs() != null) {
            line.append(",\"duration_ms\":").append(result.durationMs().longValue());
        }
        appendText(line, "message", result.message());
    }

    private static StringBuilder startOfLine(String kind) {
        return new StringBuilder(160).append("{\"format_version\":").append(FORMAT_VERSION).append(",\"kind\":\"").append(kind)
                .append('"');
    }

    private static void appendText(StringBuilder line, String field, @Nullable String value) {
        if (value != null) {
            line.append(",\"").append(field).append("\":");
            appendJsonString(line, value);
        }
    }

    private static String quoted(String text) {
        StringBuilder out = new StringBuilder();
        appendJsonString(out, text);
        return out.toString();
    }

    /** A JSON string (RFC 8259). */
    static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append("\\u").append(HexFormat.of().toHexDigits(c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
