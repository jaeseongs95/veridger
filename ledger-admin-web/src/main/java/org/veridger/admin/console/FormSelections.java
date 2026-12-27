// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.console;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/** What a refused form had chosen in a list, for the page that shows the list again. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class FormSelections {

    /**
     * The chosen rows as "id:version". A row that changed since has another version, so it is not chosen again: the choice was
     * made for what the page showed then.
     */
    static Set<String> pairs(@Nullable List<String> ids, @Nullable List<String> versions) {
        if (ids == null || versions == null) {
            return Set.of();
        }
        return IntStream.range(0, Math.min(ids.size(), versions.size())).mapToObj(i -> ids.get(i) + ":" + versions.get(i))
                .collect(Collectors.toUnmodifiableSet());
    }
}
