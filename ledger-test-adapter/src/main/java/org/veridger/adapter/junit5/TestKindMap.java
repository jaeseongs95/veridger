// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.IntPredicate;
import org.jspecify.annotations.Nullable;

/**
 * Takes the kind for a test case from the path of its source file: the file {@value #FILE_NAME} at the root of the project
 * maps path globs to kinds, and every producer of a manifest (the static scanner of the command line tool, this adapter, the
 * JavaScript and pytest adapters) reads the same file with the same rules, so one test gets one kind whoever reports it. A kind
 * declared on the test itself ({@code @VeridgerCase(kind)}, {@code veridgerCase({kind})}, {@code @veridger_case(kind=)}) wins
 * over the file; a path that no line matches is {@value #FALLBACK_KIND}.
 *
 * <p>The file is UTF-8 text, one rule per line: {@code <glob> = <KIND>}; blank lines and lines starting with {@code #} are
 * ignored, and the first matching line wins. A glob is a path relative to the root with {@code /} between segments:
 * {@code **} as a whole segment matches any number of segments (none included), {@code *} any characters within one segment,
 * {@code ?} one character within one segment; every other character stands for itself and the match tells case apart. The
 * file is required: a project without it, or with a line that is not a rule, is refused with the reason, so that no producer
 * falls back to a kind that nobody chose. The rules are the contract vector {@code adapters/contract/manifest-vectors.json}.
 */
public final class TestKindMap {

    /** The name of the file at the root of the project. */
    public static final String FILE_NAME = "veridger-test-kinds.txt";

    /** The kind for a path that no rule matches. */
    public static final String FALLBACK_KIND = "UNIT";

    /** The largest file read, in bytes. */
    static final int MAX_FILE_BYTES = 65_536;

    /** The most rules of one file. */
    static final int MAX_RULES = 1_000;

    /** The segment {@code **} of a glob, told apart from a segment of that text by its identity. */
    private static final int[] ANY_SEGMENTS = {'*', '*'};

    /** One line of the file: the segments of its glob, each as code points, and its kind. */
    private record Rule(List<int[]> segments, String kind) {
    }

    private final List<Rule> rules;

    private TestKindMap(List<Rule> rules) {
        this.rules = Collections.unmodifiableList(rules);
    }

    /**
     * Reads {@value #FILE_NAME} at {@code projectRoot}. The file is opened without following a link and must be a regular file.
     *
     * @throws IllegalStateException when the file is missing, not a regular file, too large, not UTF-8 or holds a line that
     *         is not a rule; the message names the file and the line
     */
    public static TestKindMap load(Path projectRoot) {
        Path file = projectRoot.toAbsolutePath().normalize().resolve(FILE_NAME);
        BasicFileAttributes attributes;
        try {
            attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException missing) {
            throw new IllegalStateException("the test kind map " + file + " is missing: create it with one '<glob> = <KIND>' "
                    + "rule per line (for example '**/src/integrationTest/** = INT')", missing);
        } catch (IOException unreadable) {
            throw new IllegalStateException("the test kind map " + file + " cannot be read: " + unreadable.getMessage(),
                    unreadable);
        }
        if (!attributes.isRegularFile()) {
            throw new IllegalStateException("the test kind map " + file + " is not a regular file");
        }
        if (attributes.size() > MAX_FILE_BYTES) {
            throw new IllegalStateException("the test kind map " + file + " is larger than " + MAX_FILE_BYTES + " bytes");
        }
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = in.readNBytes(MAX_FILE_BYTES + 1);
        } catch (IOException unreadable) {
            throw new IllegalStateException("the test kind map " + file + " cannot be read: " + unreadable.getMessage(),
                    unreadable);
        }
        if (bytes.length > MAX_FILE_BYTES) {
            throw new IllegalStateException("the test kind map " + file + " is larger than " + MAX_FILE_BYTES + " bytes");
        }
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException notUtf8) {
            throw new IllegalStateException("the test kind map " + file + " is not UTF-8 text", notUtf8);
        }
        try {
            return parse(text);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("the test kind map " + file + ": " + invalid.getMessage(), invalid);
        }
    }

    /**
     * The map of {@code text}, the content of the file.
     *
     * @throws IllegalArgumentException naming the first line that is not a rule
     */
    public static TestKindMap parse(String text) {
        String content = text.startsWith("\uFEFF") ? text.substring(1) : text;
        List<Rule> rules = new ArrayList<>();
        String[] lines = content.split("\r\n|\r|\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            int equals = line.lastIndexOf('=');
            if (equals < 0) {
                throw new IllegalArgumentException("line " + (i + 1) + " is not '<glob> = <KIND>'");
            }
            String glob = line.substring(0, equals).strip();
            String kind = line.substring(equals + 1).strip();
            if (glob.isEmpty()) {
                throw new IllegalArgumentException("line " + (i + 1) + " has no glob");
            }
            if (ManifestFormat.isMalformedCaseKind(kind)) {
                throw new IllegalArgumentException("line " + (i + 1) + " names the kind '" + kind
                        + "', which is not upper case letters, digits and '_' starting with a letter (at most 32)");
            }
            if (glob.startsWith("/") || glob.endsWith("/") || glob.contains("//") || glob.contains("\\")) {
                throw new IllegalArgumentException("line " + (i + 1) + " has the glob '" + glob
                        + "', which is not a relative path with '/' between segments");
            }
            if (rules.size() == MAX_RULES) {
                throw new IllegalArgumentException("more than " + MAX_RULES + " rules");
            }
            rules.add(new Rule(segmentsOf(glob, i + 1), kind));
        }
        return new TestKindMap(rules);
    }

    /**
     * The kind declared on the test when there is one, else the kind of its source path.
     *
     * @throws IllegalArgumentException when the declared kind is not upper case letters, digits and {@code _} starting with
     *         a letter (at most 32), the rule that the JavaScript and pytest adapters apply to a declared kind
     */
    public String resolve(@Nullable String declaredKind, @Nullable String relativePath) {
        if (declaredKind != null && !declaredKind.isBlank()) {
            return ManifestFormat.normalizeCaseKind(declaredKind);
        }
        return kindOf(relativePath);
    }

    /**
     * The kind of the first rule whose glob matches {@code relativePath} ({@code \} read as {@code /}, a leading {@code ./}
     * dropped), or {@value #FALLBACK_KIND}; a null path matches no rule.
     */
    public String kindOf(@Nullable String relativePath) {
        if (relativePath == null) {
            return FALLBACK_KIND;
        }
        String path = relativePath.replace('\\', '/');
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        List<int[]> segments = path.isEmpty() ? List.of() : codePoints(path);
        for (Rule rule : rules) {
            if (matchesPath(rule.segments(), segments)) {
                return rule.kind();
            }
        }
        return FALLBACK_KIND;
    }

    private static List<int[]> segmentsOf(String glob, int line) {
        List<int[]> segments = new ArrayList<>();
        for (String segment : glob.split("/", -1)) {
            if ("**".equals(segment)) {
                segments.add(ANY_SEGMENTS);
            } else if (segment.contains("**")) {
                throw new IllegalArgumentException("line " + line + " uses '**' inside a segment; it stands for whole segments only");
            } else {
                segments.add(segment.codePoints().toArray());
            }
        }
        return segments;
    }

    private static List<int[]> codePoints(String path) {
        List<int[]> segments = new ArrayList<>();
        for (String segment : path.split("/", -1)) {
            segments.add(segment.codePoints().toArray());
        }
        return segments;
    }

    private static boolean matchesPath(List<int[]> glob, List<int[]> path) {
        return matches(glob.size(), path.size(), p -> glob.get(p) == ANY_SEGMENTS,
                (p, s) -> matchesSegment(glob.get(p), path.get(s)));
    }

    private static boolean matchesSegment(int[] glob, int[] segment) {
        return matches(glob.length, segment.length, p -> glob[p] == '*', (p, s) -> glob[p] == '?' || glob[p] == segment[s]);
    }

    /** Whether the element at {@code p} of a pattern, which is not a run wildcard, takes the element at {@code s} of the input. */
    @FunctionalInterface
    private interface ElementMatch {

        boolean test(int p, int s);
    }

    /**
     * Whether a pattern matches the whole input, where a run wildcard takes any number of elements (none included) and every
     * other element of the pattern takes one. After a mismatch only the last run wildcard takes one element more: an earlier
     * one never needs to, because what lies between the two already matched at its earliest place. So the comparisons are at
     * most the length of the pattern times the length of the input, however many wildcards there are.
     */
    private static boolean matches(int patternLength, int inputLength, IntPredicate anyRun, ElementMatch one) {
        int p = 0;
        int s = 0;
        int lastRun = -1;
        int runEnd = 0;
        while (s < inputLength) {
            if (p < patternLength && anyRun.test(p)) {
                lastRun = p++;
                runEnd = s;
            } else if (p < patternLength && one.test(p, s)) {
                p++;
                s++;
            } else if (lastRun >= 0) {
                p = lastRun + 1;
                s = ++runEnd;
            } else {
                return false;
            }
        }
        while (p < patternLength && anyRun.test(p)) {
            p++;
        }
        return p == patternLength;
    }
}
