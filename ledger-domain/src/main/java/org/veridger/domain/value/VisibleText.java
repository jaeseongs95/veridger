// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import java.text.Normalizer;
import java.util.Locale;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Shared Unicode visibility and whitespace rules for every human-entered ledger text field (the fields of
 * {@link TextRule}, test case prose and references, work rules, reasons, and grant preset names).
 *
 * <p>Treats all Unicode whitespace, Unicode space separators ({@code Zs}, including NBSP {@code U+00A0},
 * figure space {@code U+2007}, and narrow NBSP {@code U+202F}), Hangul filler characters ({@code U+115F},
 * {@code U+1160}, {@code U+3164}, {@code U+FFA0}), Braille Pattern Blank ({@code U+2800}), and Combining
 * Grapheme Joiner ({@code U+034F}) as invisible edge characters. Requires at least one visible base glyph
 * (excluding standalone combining marks {@code Mn}/{@code Me}, variation selectors and the blank signs of a script,
 * {@code U+1D159}, {@code U+13441} and {@code U+13442}).
 *
 * <p>{@link #text} is the one order of the checks: a character the field may not hold is refused before anything is stripped,
 * so a control character at an edge of a value is refused, never trimmed away.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class VisibleText {

    /**
     * The value of a human-entered text field, normalized and checked the one way every such field is: CR LF and CR become LF in
     * a field of many lines, the text is put in Unicode NFC, a character the field may not hold ({@link #firstDisallowed}) is
     * refused, a value without a visible glyph is {@code null}, and a trimmed field loses its invisible edge characters.
     *
     * @throws ValidationException CONTAINS_CONTROL_CHAR naming the first character the field may not hold
     */
    public static @Nullable String text(String field, @Nullable String raw, boolean multiLine, boolean trimmed) {
        if (raw == null) {
            return null;
        }
        String value = normalize(raw, multiLine);
        int bad = firstDisallowed(value, multiLine);
        if (bad >= 0) {
            throw ValidationException.invalid(field, ValidationReason.CONTAINS_CONTROL_CHAR, codePointName(bad));
        }
        if (!hasVisibleGlyph(value)) {
            return null;
        }
        return trimmed ? stripEdges(value) : value;
    }

    /**
     * As {@link #text(String, String, boolean, boolean)}, refusing a value of more than {@code max} characters (code points).
     *
     * @throws ValidationException MUST_BE_AT_MOST_CHARS when the value is too long
     */
    public static @Nullable String text(String field, @Nullable String raw, boolean multiLine, boolean trimmed,
            int max) {
        String value = text(field, raw, multiLine, trimmed);
        if (value != null && value.codePointCount(0, value.length()) > max) {
            throw ValidationException.invalid(field, ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(max));
        }
        return value;
    }

    /**
     * Whether a caller left the one-line value {@code field} out: it is missing or has no visible glyph. It is {@link #text} that
     * decides, so a control or format character is refused and never taken for a blank.
     *
     * @throws ValidationException CONTAINS_CONTROL_CHAR naming the first character the value may not hold
     */
    public static boolean isBlank(String field, @Nullable String raw) {
        return text(field, raw, false, true) == null;
    }

    /**
     * The text made to fit a field instead of refused, for a text the ledger did not get from its author's hand (a row of an
     * older version, a scanned source): a field of one line turns CR, LF and TAB into spaces, the characters the field may not
     * hold are dropped, the rest is put in Unicode NFC and loses its invisible edges, and only then is it cut to {@code max}
     * code points (and trimmed again, as the cut may leave an edge). {@code null} when no visible glyph is left.
     */
    public static @Nullable String clipped(@Nullable String raw, boolean multiLine, int max) {
        if (raw == null) {
            return null;
        }
        String lines = multiLine ? normalize(raw, true) : raw.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        StringBuilder kept = new StringBuilder(lines.length());
        lines.codePoints().filter(cp -> !(multiLine ? isDisallowedMultiLine(cp) : isDisallowedSingleLine(cp)))
                .forEach(kept::appendCodePoint);
        String text = stripEdges(normalize(kept.toString(), multiLine));
        if (text.codePointCount(0, text.length()) > max) {
            text = stripEdges(text.substring(0, text.offsetByCodePoints(0, max)));
        }
        return hasVisibleGlyph(text) ? text : null;
    }

    /**
     * How many characters of {@code text} a reader sees, for a field with a least length: a run of invisible characters
     * ({@link #isInvisibleEdge}) between two glyphs counts once, as the gap it shows, and a combining mark or variation selector
     * not at all, so a short text cannot be filled up with characters nobody sees.
     */
    public static int visibleLength(String text) {
        String collapsed = collapseInvisibleRuns(text);
        return (int) collapsed.codePoints().filter(VisibleText::showsByItself).count();
    }

    /** The text with CR LF and CR as LF when it holds many lines, in Unicode NFC; a CR of a one-line text stays to be refused. */
    public static String normalize(String raw, boolean multiLine) {
        String lines = multiLine ? raw.replace("\r\n", "\n").replace('\r', '\n') : raw;
        return Normalizer.normalize(lines, Normalizer.Form.NFC);
    }

    /**
     * The text to look a token of a closed set up by: without its invisible edges, empty when it has no visible glyph. A text that
     * holds a character no one-line field may hold is returned as it is, so that it names no token instead of being cleaned.
     */
    public static String token(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        if (firstDisallowed(raw, false) >= 0) {
            return raw;
        }
        return hasVisibleGlyph(raw) ? stripEdges(raw) : "";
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

    /**
     * Whether {@code cp} is an {@link #isInvisibleEdge} or any control character: what a text that a program reads, such as a
     * URL, may carry unseen around its words.
     */
    public static boolean isBlankOrControl(int cp) {
        return isInvisibleEdge(cp) || Character.isISOControl(cp);
    }

    /**
     * Trims leading and trailing invisible edge characters (code-point safe). The edge characters include the white space control
     * characters (TAB, LF, CR, VT, FF and U+001C–U+001F): a validator checks the characters first ({@link #text}).
     */
    public static String stripEdges(@Nullable String text) {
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
     * variation selectors ({@code U+FE00..U+FE0F}, {@code U+E0100..U+E01EF}) or the blank signs of a script.
     */
    public static boolean hasVisibleGlyph(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            if (!isInvisibleEdge(cp) && showsByItself(cp)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    /**
     * Whether {@code cp} shows something of its own: a combining mark or a variation selector shows on the glyph before it, if at
     * all, and a blank sign shows nothing. Such a sign is no {@link #isInvisibleEdge}: it stands for itself in a notation, so it
     * is kept beside other text, and only a text of nothing else is blank.
     */
    private static boolean showsByItself(int cp) {
        int type = Character.getType(cp);
        return type != Character.NON_SPACING_MARK && type != Character.ENCLOSING_MARK
                && cp != 0x1D159 // MUSICAL SYMBOL NULL NOTEHEAD
                && cp != 0x13441 // EGYPTIAN HIEROGLYPH FULL BLANK
                && cp != 0x13442; // EGYPTIAN HIEROGLYPH HALF BLANK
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
        return String.format(Locale.ROOT, "U+%04X", cp);
    }

    /** Same as {@link #isDisallowedSingleLine(int)} except LF ({@code \n}) and TAB ({@code \t}) are permitted. */
    public static boolean isDisallowedMultiLine(int cp) {
        if (cp == '\n' || cp == '\t') {
            return false;
        }
        return isDisallowedSingleLine(cp);
    }
}
