// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.adapter.junit5;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The rules for a text of one line in a manifest, a copy without dependencies of the rules of the server for human-entered text
 * (its class {@code VisibleText}): which characters a field may not hold, which invisible characters are trimmed at its edges,
 * and when a text is blank.
 *
 * <p>{@link #strict} reads a text as the server reads it: a character that the field may not hold is refused before anything
 * is trimmed. {@link #cleaned} makes a text that the server takes out of any text: such a character is dropped.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ManifestText {

    /**
     * The value of a text field: Unicode NFC, without its invisible edges; null when it is null or has no visible character.
     *
     * @throws IllegalArgumentException naming the first character that the field may not hold, also at an edge of the text
     */
    static @Nullable String strict(String field, @Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String text = Normalizer.normalize(raw, Normalizer.Form.NFC);
        text.codePoints().filter(ManifestText::isDisallowed).findFirst().ifPresent(cp -> {
            throw new IllegalArgumentException(field + " contains a control or format character U+"
                    + String.format(Locale.ROOT, "%04X", cp));
        });
        return visibleOrNull(text);
    }

    /**
     * The text as a producer writes it: line breaks and tabs as spaces, without the characters that the field may not hold, then
     * in Unicode NFC (a dropped character may have kept two others apart) and without its invisible edges; null when nothing
     * visible is left.
     */
    static @Nullable String cleaned(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String line = raw.replace("\r\n", " ").replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
        return visibleOrNull(Normalizer.normalize(withoutDisallowed(line), Normalizer.Form.NFC));
    }

    /** The text without the characters that the field may not hold. */
    static String withoutDisallowed(String text) {
        StringBuilder kept = new StringBuilder(text.length());
        text.codePoints().filter(cp -> !isDisallowed(cp)).forEach(kept::appendCodePoint);
        return kept.toString();
    }

    /** The first {@code maxCodePoints} characters (code points) of the text. */
    static String clip(String text, int maxCodePoints) {
        return length(text) <= maxCodePoints ? text : text.substring(0, text.offsetByCodePoints(0, maxCodePoints));
    }

    /** The start of the text of at most {@code maxBytes} bytes in UTF-8, cut between two code points. */
    static String clipUtf8(String text, int maxBytes) {
        int end = 0;
        int bytes = 0;
        while (end < text.length()) {
            int next = text.offsetByCodePoints(end, 1);
            bytes += utf8Length(text.substring(end, next));
            if (bytes > maxBytes) {
                break;
            }
            end = next;
        }
        return text.substring(0, end);
    }

    /** The bytes of the text in UTF-8. */
    static int utf8Length(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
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

    /** Whether the text has a visible character of its own: no white space, filler, blank sign or mark that needs a base character. */
    private static boolean hasVisibleGlyph(String text) {
        return text.codePoints().anyMatch(cp -> !isInvisibleEdge(cp) && showsByItself(cp));
    }

    /** A blank sign shows nothing, but it stands for itself in a notation: beside other text it is kept, also at an edge. */
    private static boolean showsByItself(int cp) {
        int type = Character.getType(cp);
        return type != Character.NON_SPACING_MARK && type != Character.ENCLOSING_MARK
                && cp != 0x1D159 // MUSICAL SYMBOL NULL NOTEHEAD
                && cp != 0x13441 // EGYPTIAN HIEROGLYPH FULL BLANK
                && cp != 0x13442; // EGYPTIAN HIEROGLYPH HALF BLANK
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

    private static boolean isDisallowed(int cp) {
        int type = Character.getType(cp);
        return type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                || type == Character.UNASSIGNED || type == Character.PRIVATE_USE
                || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR;
    }
}
