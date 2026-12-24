// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Text for the files that register a program with a service manager: one word of a systemd command line and the text of an XML
 * element (a scheduled task of Windows, a property list of launchd). The server installer and the hook installer both write
 * such files and refuse the same characters: a control character, half of a surrogate pair and the two code points that XML
 * 1.0 excludes.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ServiceFileText {

    /**
     * The value as one quoted word of a systemd command line, with {@code \}, {@code "}, {@code %} and {@code $} escaped.
     *
     * @throws IllegalArgumentException when the value holds a refused character; the message does not repeat the value
     */
    public static String systemdWord(String value) {
        requirePlain(value);
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("%", "%%").replace("$", "$$") + "\"";
    }

    /**
     * The value as the text of an XML element.
     *
     * @throws IllegalArgumentException when the value holds a refused character; the message does not repeat the value
     */
    public static String xmlText(String value) {
        requirePlain(value);
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private static void requirePlain(String value) {
        if (value.codePoints().anyMatch(ServiceFileText::isRefused)) {
            throw new IllegalArgumentException(
                    "a value of a service file must not contain a control character or half of a surrogate pair");
        }
    }

    private static boolean isRefused(int character) {
        return Character.isISOControl(character) || Character.getType(character) == Character.SURROGATE
                || character == 0xFFFE || character == 0xFFFF;
    }
}
