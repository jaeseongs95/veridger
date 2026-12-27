// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import java.util.Objects;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Finds one member of a JSON object in its text. {@link AgentPipe} hands messages on as they are and needs no more of them than this;
 * the light client has no JSON library.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class JsonMember {

    private static final int HEX_DIGITS = 4;
    private static final int HEX = 16;

    /**
     * The text of the value of this member of the object, or null if it has none, the value is missing or the text is no whole object.
     * The name is found however the object writes it, also with escapes.
     */
    static @Nullable String of(String object, String name) {
        int depth = 0;
        int valueStart = -1;
        int at = 0;
        while (at < object.length()) {
            char next = object.charAt(at);
            if (next == '"') {
                int end = endOfText(object, at);
                int colon = depth == 1 && valueStart < 0 ? colonAfter(object, end) : -1;
                if (colon >= 0 && Objects.equals(name, unescaped(object, at + 1, end - 1))) {
                    valueStart = colon + 1;
                }
                at = Math.max(end, colon + 1);
                continue;
            }
            if (next == '{' || next == '[') {
                depth++;
            } else if (next == '}' || next == ']') {
                depth--;
            }
            if (valueStart >= 0 && (depth == 0 || depth == 1 && next == ',')) {
                String value = object.substring(valueStart, at).strip();
                return value.isEmpty() ? null : value;
            }
            at++;
        }
        return null;
    }

    /** Whether the two values are the same one: texts can be written with other escapes. */
    static boolean same(@Nullable String one, @Nullable String other) {
        return Objects.equals(plain(one), plain(other));
    }

    /** The value with the escapes of a text resolved; a text keeps its quotation marks, so that it is never taken for a number. */
    static @Nullable String plain(@Nullable String value) {
        return value == null || !value.startsWith("\"") ? value : unescaped(value, 0, value.length());
    }

    private static String unescaped(String text, int from, int to) {
        String part = text.substring(from, Math.max(from, to));
        if (part.indexOf('\\') < 0) {
            return part;
        }
        StringBuilder plain = new StringBuilder(part.length());
        int at = 0;
        while (at < part.length()) {
            char next = part.charAt(at++);
            if (next != '\\' || at == part.length()) {
                plain.append(next);
                continue;
            }
            char escaped = part.charAt(at++);
            if (escaped != 'u') {
                plain.append(switch (escaped) {
                    case 'b' -> '\b';
                    case 'f' -> '\f';
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    default -> escaped;
                });
                continue;
            }
            int code = hex(part, at);
            if (code < 0) {
                // no escape of JSON: what is written stands for itself
                plain.append(next).append(escaped);
                continue;
            }
            plain.append((char) code);
            at += HEX_DIGITS;
        }
        return plain.toString();
    }

    /** The number of the four hex digits at this place, or -1 if there are none. */
    private static int hex(String text, int start) {
        if (start + HEX_DIGITS > text.length()) {
            return -1;
        }
        int code = 0;
        for (int at = start; at < start + HEX_DIGITS; at++) {
            int digit = Character.digit(text.charAt(at), HEX);
            if (digit < 0) {
                return -1;
            }
            code = code * HEX + digit;
        }
        return code;
    }

    /** Where the JSON text that begins at this quotation mark is over. */
    private static int endOfText(String object, int start) {
        int at = start + 1;
        while (at < object.length() && object.charAt(at) != '"') {
            at += object.charAt(at) == '\\' ? 2 : 1;
        }
        return Math.min(at + 1, object.length());
    }

    /** The place of the colon that follows, or -1 if something else does. */
    private static int colonAfter(String object, int start) {
        int at = start;
        while (at < object.length() && Character.isWhitespace(object.charAt(at))) {
            at++;
        }
        return at < object.length() && object.charAt(at) == ':' ? at : -1;
    }
}
