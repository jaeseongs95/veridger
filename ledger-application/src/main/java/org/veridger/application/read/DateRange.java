// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.read;

import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.veridger.database.repository.DateQuery;

/**
 * The optional date range and date order of a list as the console asks for them: the range on {@code field} from
 * {@code from} (inclusive) until {@code until} (exclusive), and the order by {@code sort}, oldest first when
 * {@code ascending}. A {@code null} field, bound or sort is not asked for. The services turn it into the query of the
 * repository; the callers never see that query.
 *
 * @param field     the date the range applies to, or {@code null} without a range
 * @param from      the first instant of the range, or {@code null}
 * @param until     the instant the range ends before, or {@code null}
 * @param sort      the date the list is ordered by, or {@code null} for the default order of the list
 * @param ascending whether the order by {@code sort} is oldest first
 */
public record DateRange(@Nullable Column field, @Nullable Instant from, @Nullable Instant until, @Nullable Column sort,
        boolean ascending) {

    /** The dates a list can be ranged or ordered by. */
    public enum Column {

        /** The time an item was created. */
        CREATED,

        /** The time an item was last changed. */
        UPDATED,

        /** The time a history row was written. */
        OCCURRED
    }

    /** No range and the default order. */
    public static final DateRange NONE = new DateRange(null, null, null, null, false);

    /** The same range and order as the query of the repository. */
    DateQuery query() {
        return new DateQuery(column(field), from, until, column(sort), ascending);
    }

    private static DateQuery.@Nullable Column column(@Nullable Column column) {
        return column == null ? null : DateQuery.Column.valueOf(column.name());
    }
}
