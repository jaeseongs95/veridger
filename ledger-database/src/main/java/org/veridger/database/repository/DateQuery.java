// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.time.UtcTime;

/** Optional date range and keyset order. SQL column names come from the fixed column set. */
public record DateQuery(@Nullable Column field, @Nullable Instant from, @Nullable Instant until,
        @Nullable Column sort, boolean ascending) {

    public enum Column {
        CREATED, UPDATED, OCCURRED
    }

    public static final DateQuery NONE = new DateQuery(null, null, null, null, false);

    public Object cursorCriteria(Object defaults) {
        return equals(NONE) ? defaults : java.util.List.of(defaults, this);
    }

    public DateQuery defaultOrder(Column column, boolean oldestFirst) {
        return sort == null ? new DateQuery(field, from, until, column, oldestFirst) : this;
    }

    public @Nullable Instant sortKey(@Nullable Instant created, @Nullable Instant updated) {
        return sort == Column.UPDATED ? updated : created;
    }

    /**
     * Binds the range to the four parameters of a fixed statement ({@code createdFrom}, {@code createdUntil}, {@code updatedFrom}
     * and {@code updatedUntil}); those of the column that is not asked for are null.
     *
     * @param item what the list holds, as a refusal names it
     * @throws IllegalArgumentException when the range is of a time that the items do not have
     */
    JdbcClient.StatementSpec bindItemRange(JdbcClient.StatementSpec stmt, String item) {
        if (field == Column.OCCURRED && (from != null || until != null)) {
            throw new IllegalArgumentException("unsupported " + item + " date column: " + field);
        }
        boolean created = field == Column.CREATED;
        boolean updated = field == Column.UPDATED;
        return stmt.param("createdFrom", created ? UtcTime.toDb(from) : null, Types.TIMESTAMP)
                .param("createdUntil", created ? UtcTime.toDb(until) : null, Types.TIMESTAMP)
                .param("updatedFrom", updated ? UtcTime.toDb(from) : null, Types.TIMESTAMP)
                .param("updatedUntil", updated ? UtcTime.toDb(until) : null, Types.TIMESTAMP);
    }

    JdbcClient.StatementSpec bindSeek(JdbcClient.StatementSpec stmt, @Nullable Instant after, Object id) {
        if (after != null) {
            stmt = stmt.param("dateAfter", UtcTime.toDb(after));
        }
        return stmt.param("dateAfterId", id);
    }
}
