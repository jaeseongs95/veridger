// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.util.Locale;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.veridger.domain.value.VisibleText;

/**
 * The detail of a row of the owner's audit trail is one line of {@code name=value} pairs. A value that a person typed can hold
 * anything that such a line is made of, so it stands in it as {@link #quoted}, and nothing in it reads as the next pair.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class AuditDetail {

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
