// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * Finds one member of a JSON object in its text. {@link AgentPipe} hands messages on as they are and needs no more of them than this;
 * the light client has no JSON library.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class JsonMember {

    /** The text of the value of this member of the object, or null if it has none or the text is no whole object. */
    static @Nullable String of(String object, String name) {
        int depth = 0;
        int valueStart = -1;
        int at = 0;
        while (at < object.length()) {
            char next = object.charAt(at);
            if (next == '"') {
                int end = endOfText(object, at);
                int colon = depth == 1 && valueStart < 0 ? colonAfter(object, end) : -1;
                if (colon >= 0 && end - at == name.length() + 2 && object.startsWith(name, at + 1)) {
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
                return object.substring(valueStart, at).strip();
            }
            at++;
        }
        return null;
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
