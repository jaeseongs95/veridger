// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * The one place that turns a keyword into the pattern of an ANSI {@code LIKE ... ESCAPE '\'}: {@code %}, {@code _} and the
 * backslash of the keyword are literal, so a keyword can never act as a wildcard. The keyword search of the defects and the
 * keyword search over all kinds share it.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class LikePattern {

    /** The pattern that matches a text that contains {@code keyword} (the bind value of the {@code LIKE}). */
    static String contains(String keyword) {
        return "%" + escaped(keyword) + "%";
    }

    /** The pattern that matches a text that starts with {@code prefix} (the bind value of the {@code LIKE}). */
    static String startsWith(String prefix) {
        return escaped(prefix) + "%";
    }

    /** The pattern that matches a text that ends with {@code suffix} (the bind value of the {@code LIKE}). */
    static String endsWith(String suffix) {
        return "%" + escaped(suffix);
    }

    private static String escaped(String keyword) {
        return keyword.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
