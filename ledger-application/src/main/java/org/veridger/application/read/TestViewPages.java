// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.util.List;
import java.util.function.Function;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.domain.value.PageCursor;

/** The pages of the views of {@code ledger_tests}: what their cursors fit, and how a page is cut. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class TestViewPages {

    /** The key of the pages of a view. */
    record Filter(String project, @Nullable String milestone, String view, @Nullable String id,
            TestCaseRepository.CaseFilter cases, boolean unmetOnly) {

        /** The key of the pages of a view that takes none of the filters of the catalog. */
        static Filter of(String project, String milestone, String view, @Nullable String id, boolean unmetOnly) {
            return new Filter(project, milestone, view, id, TestCaseRepository.CaseFilter.ALL, unmetOnly);
        }
    }

    /** The page of the first {@code limit} of {@code rows}, of which one more was read to tell whether more follow. */
    static <T, R> Page<R> page(Cursors cursors, List<T> rows, int limit, Filter filter, Function<T, R> view,
            Function<T, String> id) {
        boolean truncated = rows.size() > limit;
        return cursors.page(new KeysetPage<>(truncated ? rows.subList(0, limit) : rows, truncated), PageCursor.Kind.TESTS,
                filter, view, _ -> null, id);
    }
}
