// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.seed;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.value.CodeValue;
import org.veridger.domain.value.TextRule;
import org.veridger.domain.value.VisibleText;

/**
 * The two text files of the seed (class path resources of this module), checked: a bad line is
 * refused with a message that names the file and the line, so no seed is ever taken from a half-valid source. The bytes are
 * read by {@link SeedBundle}; this class decodes them as strict UTF-8 and checks every line. A line of spaces and tabs only is
 * an empty line; a line of any other character that does not show is a bad line, never skipped. The texts are read in Unicode NFC,
 * as the text fields of the ledger store them.
 *
 * <ul>
 * <li>{@value #CATEGORIES}: tab separated, a header line and one line per code: {@code code}, the Korean and the English name,
 * the Korean and the English description. The sort order is the position in the file (10, 20, ...), the group is
 * {@code ISSUE_CATEGORY}, the state {@code ACTIVE}.</li>
 * <li>{@value #DEFAULTS_FILE}: {@code name=value} lines, {@code #} starts a comment line, which may hold a tab and no other
 * character that does not show; the defaults of the installation (the instance name, the ports).</li>
 * </ul>
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class SeedSources {

    public static final String CATEGORIES = "issue-categories.tsv";
    public static final String DEFAULTS_FILE = "install-defaults.properties";

    /** The distance between two sort orders, so that the owner can put a code between two of the seed. */
    static final int SORT_STEP = 10;

    private static final String HEADER = "code\tname_ko\tname_en\tdescription_ko\tdescription_en";
    private static final int COLUMNS = 5;
    /** The lengths count characters (code points), as the text rules of the ledger count them. */
    private static final int MAX_NAME = TextRule.CODE_NAME.max();
    private static final int MAX_DESCRIPTION = TextRule.CODE_DESCRIPTION.max();
    private static final int MAX_VALUE = 200;
    private static final Pattern DEFAULT_NAME = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    /** The codes of {@value #CATEGORIES}, given as its bytes, in its order. */
    static List<SeedCode> codes(byte[] content) {
        String file = CATEGORIES;
        List<String> lines = lines(file, content);
        if (lines.isEmpty() || !HEADER.equals(lines.getFirst())) {
            throw problem(file, 1, "the first line must be the header: code, name_ko, name_en, description_ko, description_en "
                    + "separated by tabs");
        }
        List<SeedCode> codes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int index = 1; index < lines.size(); index++) {
            String line = lines.get(index);
            if (isEmptyLine(line)) {
                continue;
            }
            int number = index + 1;
            String[] cells = line.split("\t", -1);
            if (cells.length != COLUMNS) {
                throw problem(file, number, "expected " + COLUMNS + " columns separated by tabs but found " + cells.length);
            }
            for (String cell : cells) {
                if (hasDisallowed(cell)) {
                    throw problem(file, number, "a column holds a control character");
                }
                if (isBlankOrPadded(cell)) {
                    throw problem(file, number, "a column is empty or has white space around it");
                }
            }
            if (!CodeValue.FORMAT.matcher(cells[0]).matches()) {
                throw problem(file, number, "the code must be a letter, then letters, digits or underscores, at most 32");
            }
            if (length(cells[1]) > MAX_NAME || length(cells[2]) > MAX_NAME || length(cells[3]) > MAX_DESCRIPTION
                    || length(cells[4]) > MAX_DESCRIPTION) {
                throw problem(file, number, "a name is longer than " + MAX_NAME + " or a description longer than " + MAX_DESCRIPTION);
            }
            if (!seen.add(cells[0])) {
                throw problem(file, number, "the code is there twice");
            }
            codes.add(new SeedCode(CodeGroup.ISSUE_CATEGORY, cells[0], cells[1], cells[2], cells[3], cells[4],
                    SORT_STEP * (codes.size() + 1), CodeState.ACTIVE));
        }
        if (codes.isEmpty()) {
            throw problem(file, 1, "the file has no code");
        }
        return List.copyOf(codes);
    }

    /** The defaults of {@value #DEFAULTS_FILE}, given as its bytes, in its order. */
    static Map<String, String> defaults(byte[] content) {
        String file = DEFAULTS_FILE;
        List<String> lines = lines(file, content);
        Map<String, String> defaults = new LinkedHashMap<>();
        for (int index = 0; index < lines.size(); index++) {
            String line = lines.get(index);
            int number = index + 1;
            if (isEmptyLine(line)) {
                continue;
            }
            if (line.startsWith("#")) {
                if (VisibleText.firstDisallowed(line, true) >= 0) {
                    throw problem(file, number, "the comment holds a control character");
                }
                continue;
            }
            int equals = line.indexOf('=');
            if (equals < 0) {
                throw problem(file, number, "expected name=value");
            }
            String name = line.substring(0, equals);
            String value = line.substring(equals + 1);
            if (!DEFAULT_NAME.matcher(name).matches()) {
                throw problem(file, number, "the name must be lower case letters, digits and hyphens, a letter first");
            }
            if (hasDisallowed(value) || isBlankOrPadded(value) || length(value) > MAX_VALUE) {
                throw problem(file, number, "the value is empty, has white space around it, holds a control character or is "
                        + "longer than " + MAX_VALUE);
            }
            if (defaults.putIfAbsent(name, value) != null) {
                throw problem(file, number, "the name is there twice");
            }
        }
        if (defaults.isEmpty()) {
            throw problem(file, 1, "the file has no default");
        }
        return Collections.unmodifiableMap(defaults);
    }

    private static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    private static boolean isEmptyLine(String line) {
        return line.chars().allMatch(c -> c == ' ' || c == '\t');
    }

    /** Whether the text holds a character that no one-line text field of the ledger may hold. */
    private static boolean hasDisallowed(String text) {
        return VisibleText.firstDisallowed(text, false) >= 0;
    }

    /** Whether the text shows nothing or has an invisible character at an edge, as the text fields of the ledger judge it. */
    private static boolean isBlankOrPadded(String text) {
        return !VisibleText.hasVisibleGlyph(text) || !Objects.equals(VisibleText.stripEdges(text), text);
    }

    /**
     * The lines of the content as strict UTF-8: a malformed byte is refused, never replaced. A line ends at a line feed, a carriage
     * return or both; a last line break makes no empty last line.
     */
    private static List<String> lines(String file, byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString().lines()
                    .map(line -> VisibleText.normalize(line, false)).toList();
        } catch (CharacterCodingException e) {
            throw new SeedUnavailableException("the seed source " + file + " cannot be read as UTF-8 text: " + e, e);
        }
    }

    private static SeedUnavailableException problem(String file, int line, String text) {
        return new SeedUnavailableException(file + ":" + line + ": " + text);
    }
}
