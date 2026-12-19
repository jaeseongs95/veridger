// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

/**
 * Shared Unicode visibility and whitespace rules for every human-entered ledger text field (the fields of
 * {@link TextRule}, test case prose and references, work rules, and grant preset names).
 *
 * <p>Treats all Unicode whitespace, Unicode space separators ({@code Zs}, including NBSP {@code U+00A0},
 * figure space {@code U+2007}, and narrow NBSP {@code U+202F}), Hangul filler characters ({@code U+115F},
 * {@code U+1160}, {@code U+3164}, {@code U+FFA0}), Braille Pattern Blank ({@code U+2800}), and Combining
 * Grapheme Joiner ({@code U+034F}) as invisible edge characters, and requires at least one visible base
 * glyph (excluding standalone combining marks {@code Mn}/{@code Me} and variation selectors).
 */
public final class VisibleText {

    private VisibleText() {
    }

    /** Whether {@code cp} is an invisible whitespace or blank-filler character trimmed at text boundaries. */
    public static boolean isInvisibleEdge(int cp) {
        return Character.isWhitespace(cp)
                || Character.getType(cp) == Character.SPACE_SEPARATOR
                || cp == 0x3164 // HANGUL FILLER
                || cp == 0x115F // HANGUL CHOSEONG FILLER
                || cp == 0x1160 // HANGUL JUNGSEONG FILLER
                || cp == 0xFFA0 // HALFWIDTH HANGUL FILLER
                || cp == 0x2800 // BRAILLE PATTERN BLANK
                || cp == 0x034F; // COMBINING GRAPHEME JOINER
    }

    /** Trims leading and trailing invisible edge characters (code-point safe). */
    public static String stripEdges(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        int len = text.length();
        int start = 0;
        while (start < len) {
            int cp = text.codePointAt(start);
            if (!isInvisibleEdge(cp)) {
                break;
            }
            start += Character.charCount(cp);
        }
        int end = len;
        while (end > start) {
            int cp = text.codePointBefore(end);
            if (!isInvisibleEdge(cp)) {
                break;
            }
            end -= Character.charCount(cp);
        }
        return text.substring(start, end);
    }

    /**
     * Returns {@code true} if {@code text} contains at least one visible base glyph — rejecting strings
     * composed solely of whitespace, blank fillers, standalone combining marks ({@code Mn}/{@code Me}),
     * or variation selectors ({@code U+FE00..U+FE0F}, {@code U+E0100..U+E01EF}).
     */
    public static boolean hasVisibleGlyph(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int type = Character.getType(cp);
            if (!isInvisibleEdge(cp) && type != Character.NON_SPACING_MARK && type != Character.ENCLOSING_MARK) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    /** Collapses contiguous runs of invisible edge characters to a single ASCII space and trims both ends. */
    public static String collapseInvisibleRuns(String text) {
        String stripped = stripEdges(text);
        if (stripped.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(stripped.length());
        boolean inRun = false;
        for (int i = 0; i < stripped.length(); ) {
            int cp = stripped.codePointAt(i);
            if (isInvisibleEdge(cp)) {
                if (!inRun) {
                    out.append(' ');
                    inRun = true;
                }
            } else {
                out.appendCodePoint(cp);
                inRun = false;
            }
            i += Character.charCount(cp);
        }
        return out.toString();
    }

    /** Whether {@code cp} is a disallowed control, format/bidi, surrogate, unassigned, private-use, or line/paragraph separator. */
    public static boolean isDisallowedSingleLine(int cp) {
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.UNASSIGNED || type == Character.PRIVATE_USE
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }

    /**
     * The first code point of {@code text} that a field of this kind may not hold ({@link #isDisallowedSingleLine} or
     * {@link #isDisallowedMultiLine}), or {@code -1} when there is none.
     */
    public static int firstDisallowed(String text, boolean multiLine) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (multiLine ? isDisallowedMultiLine(cp) : isDisallowedSingleLine(cp)) {
                return cp;
            }
            i += Character.charCount(cp);
        }
        return -1;
    }

    /** The code point as {@code U+XXXX}, the argument of the reasons that name a character a field may not hold. */
    public static String codePointName(int cp) {
        return String.format(java.util.Locale.ROOT, "U+%04X", cp);
    }

    /** Same as {@link #isDisallowedSingleLine(int)} except LF ({@code \n}) and TAB ({@code \t}) are permitted. */
    public static boolean isDisallowedMultiLine(int cp) {
        if (cp == '\n' || cp == '\t') {
            return false;
        }
        return isDisallowedSingleLine(cp);
    }
}
