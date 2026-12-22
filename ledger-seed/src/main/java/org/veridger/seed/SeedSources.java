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
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The two text files of the seed (written in {@code ledger-cli/src/seed}, packed as class path resources), checked: a bad line is
 * refused with a message that names the file and the line, so no seed is ever taken from a half-valid source. The bytes are
 * read by {@link SeedBundle}; this class decodes them as strict UTF-8 and checks every line. A line of spaces and tabs only is
 * an empty line; a line of any other character that does not show is a bad line, never skipped.
 *
 * <ul>
 * <li>{@value #CATEGORIES}: tab separated, a header line and one line per code: {@code code}, the Korean and the English name,
 * the Korean and the English description. The sort order is the position in the file (10, 20, ...), the group is
 * {@code ISSUE_CATEGORY}, the state {@code ACTIVE}.</li>
 * <li>{@value #DEFAULTS_FILE}: {@code name=value} lines, {@code #} starts a comment line; the defaults of the installation (the
 * instance name, the ports).</li>
 * </ul>
 */
public final class SeedSources {

    public static final String CATEGORIES = "issue-categories.tsv";
    public static final String DEFAULTS_FILE = "install-defaults.properties";

    /** The group of the codes of {@value #CATEGORIES}: the code list of the issue categories of the ledger. */
    static final String CATEGORY_GROUP = "ISSUE_CATEGORY";
    /** The state of every code of the seed. */
    static final String ACTIVE = "ACTIVE";

    /** The distance between two sort orders, so that the owner can put a code between two of the seed. */
    static final int SORT_STEP = 10;

    private static final String HEADER = "code\tname_ko\tname_en\tdescription_ko\tdescription_en";
    private static final int COLUMNS = 5;
    /** The lengths count characters (code points), as the text rules of the ledger count them. */
    private static final int MAX_NAME = 200;
    private static final int MAX_DESCRIPTION = 500;
    private static final int MAX_VALUE = 200;
    /** The format of a code of the ledger ({@code CodeValue}). */
    private static final Pattern CODE = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");
    private static final Pattern DEFAULT_NAME = Pattern.compile("[a-z][a-z0-9-]{0,63}");

    private SeedSources() {
    }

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
                if (cell.isEmpty() || hasInvisibleEdge(cell) || lacksVisibleGlyph(cell)) {
                    throw problem(file, number, "a column is empty or has white space around it");
                }
            }
            if (!CODE.matcher(cells[0]).matches()) {
                throw problem(file, number, "the code must be a letter, then letters, digits or underscores, at most 32");
            }
            if (length(cells[1]) > MAX_NAME || length(cells[2]) > MAX_NAME || length(cells[3]) > MAX_DESCRIPTION
                    || length(cells[4]) > MAX_DESCRIPTION) {
                throw problem(file, number, "a name is longer than " + MAX_NAME + " or a description longer than " + MAX_DESCRIPTION);
            }
            if (!seen.add(cells[0])) {
                throw problem(file, number, "the code is there twice");
            }
            codes.add(new SeedCode(CATEGORY_GROUP, cells[0], cells[1], cells[2], cells[3], cells[4],
                    SORT_STEP * (codes.size() + 1), ACTIVE));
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
            if (isEmptyLine(line) || line.startsWith("#")) {
                continue;
            }
            int number = index + 1;
            int equals = line.indexOf('=');
            if (equals < 0) {
                throw problem(file, number, "expected name=value");
            }
            String name = line.substring(0, equals);
            String value = line.substring(equals + 1);
            if (!DEFAULT_NAME.matcher(name).matches()) {
                throw problem(file, number, "the name must be lower case letters, digits and hyphens, a letter first");
            }
            if (value.isEmpty() || hasDisallowed(value) || hasInvisibleEdge(value) || lacksVisibleGlyph(value)
                    || length(value) > MAX_VALUE) {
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

    /** Matches the disallowed character rule of the ledger text fields without pulling in the domain module. */
    private static boolean hasDisallowed(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                    || type == Character.UNASSIGNED || type == Character.PRIVATE_USE
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    /** Matches the invisible edge character rule of the ledger text fields (code-point safe). */
    private static boolean isInvisibleEdge(int cp) {
        return Character.isWhitespace(cp)
                || Character.getType(cp) == Character.SPACE_SEPARATOR
                || cp == 0x3164
                || cp == 0x115F
                || cp == 0x1160
                || cp == 0xFFA0
                || cp == 0x2800
                || cp == 0x034F;
    }

    private static boolean hasInvisibleEdge(String text) {
        return isInvisibleEdge(text.codePointAt(0)) || isInvisibleEdge(text.codePointBefore(text.length()));
    }

    private static boolean lacksVisibleGlyph(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int type = Character.getType(cp);
            if (!isInvisibleEdge(cp) && type != Character.NON_SPACING_MARK && type != Character.ENCLOSING_MARK) {
                return false;
            }
            i += Character.charCount(cp);
        }
        return true;
    }

    /**
     * The lines of the content as strict UTF-8: a malformed byte is refused, never replaced. A line ends at a line feed, a carriage
     * return or both; a last line break makes no empty last line.
     */
    private static List<String> lines(String file, byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString().lines().toList();
        } catch (CharacterCodingException e) {
            throw new SeedUnavailableException("the seed source " + file + " cannot be read as UTF-8 text: " + e, e);
        }
    }

    private static SeedUnavailableException problem(String file, int line, String text) {
        return new SeedUnavailableException(file + ":" + line + ": " + text);
    }
}
