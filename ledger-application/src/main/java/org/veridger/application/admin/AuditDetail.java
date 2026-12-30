// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.value.VisibleText;

/**
 * The detail of a row of the owner's audit trail is one line of {@code name=value} pairs. A value that a person typed can hold
 * anything that such a line is made of, so it stands in it as {@link #quoted}, and nothing in it reads as the next pair.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AuditDetail {

    /** One {@code name=value} of a detail; a detail that is no such line is one value with an empty name. */
    public record Pair(String name, String value) {
    }

    private static final Pattern NAME = Pattern.compile("([a-z][a-z0-9_]*)=");
    private static final Pattern NEXT_PAIR = Pattern.compile(" (?=[a-z][a-z0-9_]*=)");
    /** The names whose value is a text a person typed, stored unquoted as the last of its line. */
    private static final Set<String> TO_THE_END = Set.of("reason", "note");

    /**
     * The pairs of a stored detail, in their order; a quoted value is given as the text it quotes (to the end when the line
     * was cut to the length of its column). Nothing is stored differently for this.
     */
    public static List<Pair> pairs(@Nullable String detail) {
        if (detail == null || detail.isEmpty()) {
            return List.of();
        }
        List<Pair> pairs = new ArrayList<>();
        Matcher name = NAME.matcher(detail);
        int at = 0;
        while (at < detail.length()) {
            if (!name.region(at, detail.length()).lookingAt()) {
                return List.of(new Pair("", detail));
            }
            String key = name.group(1);
            int from = name.end();
            int end = detail.length();
            if (TO_THE_END.contains(key)) {
                pairs.add(new Pair(key, detail.substring(from)));
            } else if (detail.startsWith("\"", from)) {
                StringBuilder value = new StringBuilder();
                end = unquote(detail, from + 1, value);
                if (end < detail.length() && detail.charAt(end) != ' ') {
                    return List.of(new Pair("", detail));
                }
                pairs.add(new Pair(key, value.toString()));
            } else {
                Matcher next = NEXT_PAIR.matcher(detail);
                if (next.find(from)) {
                    end = next.start();
                }
                pairs.add(new Pair(key, detail.substring(from, end)));
            }
            at = end + 1;
        }
        return pairs;
    }

    /** Appends the text quoted from {@code from} on to {@code out}; returns the position after its closing quote. */
    private static int unquote(String detail, int from, StringBuilder out) {
        int i = from;
        while (i < detail.length()) {
            char c = detail.charAt(i);
            if (c == '"') {
                return i + 1;
            }
            if (c != '\\' || i + 1 == detail.length()) {
                out.append(c);
                i++;
            } else if (detail.charAt(i + 1) == 'u' && i + 6 <= detail.length() && isHex(detail, i + 2, i + 6)) {
                out.append((char) HexFormat.fromHexDigits(detail, i + 2, i + 6));
                i += 6;
            } else {
                out.append(detail.charAt(i + 1));
                i += 2;
            }
        }
        return i;
    }

    private static boolean isHex(String text, int from, int to) {
        return text.substring(from, to).chars().allMatch(HexFormat::isHexDigit);
    }

    /**
     * The text in double quotes, with a backslash before a quote and a backslash of its own; a character that a field of one line
     * may not hold, which only a row of an older version still has, stands as its escape of four hexadecimal digits.
     */
    public static String quoted(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            int length = Character.charCount(cp);
            if (cp == '"' || cp == '\\') {
                out.append('\\').append((char) cp);
            } else if (VisibleText.isDisallowedSingleLine(cp)) {
                text.substring(i, i + length).chars()
                        .forEach(unit -> out.append(String.format(Locale.ROOT, "\\u%04X", unit)));
            } else {
                out.appendCodePoint(cp);
            }
            i += length;
        }
        return out.append('"').toString();
    }
}
