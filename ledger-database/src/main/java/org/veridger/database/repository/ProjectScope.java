// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import java.util.Set;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;

/**
 * The project scope of a list query: a chosen project, an allow-list of the projects the caller may read, both, or
 * neither. A query with an allow-list and no chosen project runs once per chunk of the list ({@link InLists}).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ProjectScope {

    /** Whether the scope lets no row through: an empty allow-list, or a chosen project outside the allow-list. */
    static <T> boolean excludesAll(@Nullable T project, @Nullable Set<T> allowed) {
        return allowed != null && (allowed.isEmpty() || (project != null && !allowed.contains(project)));
    }

    /** Whether the query spans the allow-list (no chosen project), so that it runs once per chunk of it. */
    static <T> boolean spansAllowed(@Nullable T project, @Nullable Set<T> allowed) {
        return project == null && allowed != null;
    }

    /**
     * The ids of the allow-list in sorted order, cut so that a statement binding them {@code occurrences} times stays
     * within the limits of {@link InLists}.
     */
    static <T> List<List<String>> chunks(Set<T> allowed, Function<T, String> id, int occurrences) {
        return InLists.chunks(allowed.stream().map(id).sorted().toList(), occurrences);
    }
}
