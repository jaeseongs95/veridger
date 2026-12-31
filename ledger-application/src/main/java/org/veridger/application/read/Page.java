// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * One page of a list: the items, whether more follow ({@code truncated}) and, when they do, the cursor of the next
 * page. The cursor is opaque, belongs to one list and the filters it was made with, and holds only a position.
 */
public record Page<T>(List<T> items, boolean truncated, @Nullable String nextCursor, @Nullable Long matchingCount) {

    /** A page without a count of the matches. */
    public static <T> Page<T> of(List<T> items, boolean truncated, @Nullable String nextCursor) {
        return new Page<>(items, truncated, nextCursor, null);
    }

    public Page<T> withMatchingCount(long count) {
        return new Page<>(items, truncated, nextCursor, count);
    }

    public Page {
        items = List.copyOf(items);
    }
}
