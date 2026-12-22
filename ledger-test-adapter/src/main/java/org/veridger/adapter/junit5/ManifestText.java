// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.text.Normalizer;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * The text rules of a manifest, a copy without dependencies of the rules of the server for human-entered text (its class
 * {@code VisibleText}): which characters a field may not hold, which invisible characters are trimmed at its edges, and when
 * a text is blank.
 *
 * <p>{@link #strict} reads a text as the server reads it: a character that the field may not hold is refused before anything
 * is trimmed. {@link #cleaned} makes a text that the server takes out of any text: such a character is dropped.
 */
final class ManifestText {

    private ManifestText() {
    }

    /**
     * The value of a text field: line ends as LF in a field of many lines, Unicode NFC, without its invisible edges; null when
     * it is null or has no visible character.
     *
     * @throws IllegalArgumentException naming the first character that the field may not hold, also at an edge of the text
     */
    static @Nullable String strict(String field, @Nullable String raw, boolean multiLine) {
        if (raw == null) {
            return null;
        }
        String text = normalize(raw, multiLine);
        text.codePoints().filter(cp -> isDisallowed(cp, multiLine)).findFirst().ifPresent(cp -> {
            throw new IllegalArgumentException(field + " contains a control or format character U+"
                    + String.format(Locale.ROOT, "%04X", cp));
        });
        return hasVisibleGlyph(text) ? stripEdges(text) : null;
    }

    /**
     * The text as a producer writes it: line breaks and tabs as spaces in a field of one line, line ends as LF in a field of
     * many, Unicode NFC, without the characters that the field may not hold and without its invisible edges; null when nothing
     * visible is left.
     */
    static @Nullable String cleaned(@Nullable String raw, boolean multiLine) {
        if (raw == null) {
            return null;
        }
        String lines = multiLine ? raw
                : raw.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        return visibleOrNull(withoutDisallowed(normalize(lines, multiLine), multiLine));
    }

    /** As {@link #cleaned(String, boolean)}, clipped to {@code maxCodePoints} and trimmed again. */
    static @Nullable String cleaned(@Nullable String raw, boolean multiLine, int maxCodePoints) {
        String text = cleaned(raw, multiLine);
        return text == null ? null : visibleOrNull(clip(text, maxCodePoints));
    }

    /** The text without the characters that the field may not hold. */
    static String withoutDisallowed(String text, boolean multiLine) {
        StringBuilder kept = new StringBuilder(text.length());
        text.codePoints().filter(cp -> !isDisallowed(cp, multiLine)).forEach(kept::appendCodePoint);
        return kept.toString();
    }

    /** The first {@code maxCodePoints} characters (code points) of the text. */
    static String clip(String text, int maxCodePoints) {
        return length(text) <= maxCodePoints ? text : text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
    }

    /** The characters (code points) of the text. */
    static int length(String text) {
        return text.codePointCount(0, text.length());
    }

    /** The text without the invisible characters at its edges. */
    static String stripEdges(String text) {
        int start = 0;
        while (start < text.length() && isInvisibleEdge(text.codePointAt(start))) {
            start += Character.charCount(text.codePointAt(start));
        }
        int end = text.length();
        while (end > start && isInvisibleEdge(text.codePointBefore(end))) {
            end -= Character.charCount(text.codePointBefore(end));
        }
        return text.substring(start, end);
    }

    private static @Nullable String visibleOrNull(String text) {
        return hasVisibleGlyph(text) ? stripEdges(text) : null;
    }

    private static String normalize(String raw, boolean multiLine) {
        String lines = multiLine ? raw.replace("\r\n", "\n").replace('\r', '\n') : raw;
        return Normalizer.normalize(lines, Normalizer.Form.NFC);
    }

    /** Whether the text has a visible character of its own: not white space, a filler or a mark that needs a base character. */
    private static boolean hasVisibleGlyph(String text) {
        return text.codePoints().anyMatch(cp -> !isInvisibleEdge(cp)
                && Character.getType(cp) != Character.NON_SPACING_MARK && Character.getType(cp) != Character.ENCLOSING_MARK);
    }

    private static boolean isInvisibleEdge(int cp) {
        return Character.isWhitespace(cp)
                || Character.getType(cp) == Character.SPACE_SEPARATOR
                || cp == 0x3164 // HANGUL FILLER
                || cp == 0x115F // HANGUL CHOSEONG FILLER
                || cp == 0x1160 // HANGUL JUNGSEONG FILLER
                || cp == 0xFFA0 // HALFWIDTH HANGUL FILLER
                || cp == 0x2800 // BRAILLE PATTERN BLANK
                || cp == 0x034F; // COMBINING GRAPHEME JOINER
    }

    private static boolean isDisallowed(int cp, boolean multiLine) {
        if (multiLine && (cp == '\n' || cp == '\t')) {
            return false;
        }
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.UNASSIGNED || type == Character.PRIVATE_USE
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }
}
