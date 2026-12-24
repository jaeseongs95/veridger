// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.tool;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/** Reads the lists of the payload records: the JSON of an answer may leave an empty list out. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class OmittedLists {

    /** An unmodifiable copy of the list, or the empty list when the JSON left it out. */
    static <T> List<T> orEmpty(@Nullable List<T> list) {
        return list == null ? List.of() : List.copyOf(list);
    }
}
