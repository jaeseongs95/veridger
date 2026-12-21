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
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * The kind of a test case taken from the path of its source file: the file {@value #FILE_NAME} at the root of the project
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

    /** The kind of a path that no rule matches. */
    public static final String FALLBACK_KIND = "UNIT";

    /** The largest file read, in bytes. */
    static final int MAX_FILE_BYTES = 65_536;

    /** The most rules of one file. */
    static final int MAX_RULES = 1_000;

    private static final Pattern KIND = Pattern.compile("[A-Z][A-Z0-9_]{0,31}");

    private record Rule(String glob, List<Object> segments, String kind) {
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
            if (!KIND.matcher(kind).matches()) {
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
            rules.add(new Rule(glob, compile(glob, i + 1), kind));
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
        String[] segments = path.isEmpty() ? new String[0] : path.split("/", -1);
        for (Rule rule : rules) {
            if (matches(rule.segments(), 0, segments, 0)) {
                return rule.kind();
            }
        }
        return FALLBACK_KIND;
    }

    private static final Object ANY_SEGMENTS = new Object();

    private static List<Object> compile(String glob, int line) {
        List<Object> segments = new ArrayList<>();
        for (String segment : glob.split("/", -1)) {
            if ("**".equals(segment)) {
                segments.add(ANY_SEGMENTS);
                continue;
            }
            if (segment.contains("**")) {
                throw new IllegalArgumentException("line " + line + " uses '**' inside a segment; it stands for whole segments only");
            }
            StringBuilder regex = new StringBuilder();
            StringBuilder literal = new StringBuilder();
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (c == '*' || c == '?') {
                    if (!literal.isEmpty()) {
                        regex.append(Pattern.quote(literal.toString()));
                        literal.setLength(0);
                    }
                    regex.append(c == '*' ? "[^/]*" : "[^/]");
                } else {
                    literal.append(c);
                }
            }
            if (!literal.isEmpty()) {
                regex.append(Pattern.quote(literal.toString()));
            }
            segments.add(Pattern.compile(regex.toString()));
        }
        return segments;
    }

    private static boolean matches(List<Object> pattern, int p, String[] path, int s) {
        if (p == pattern.size()) {
            return s == path.length;
        }
        Object segment = pattern.get(p);
        if (segment == ANY_SEGMENTS) {
            for (int next = s; next <= path.length; next++) {
                if (matches(pattern, p + 1, path, next)) {
                    return true;
                }
            }
            return false;
        }
        return s < path.length && ((Pattern) segment).matcher(path[s]).matches() && matches(pattern, p + 1, path, s + 1);
    }
}
