// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.time.UtcTime;

/** Optional date range and keyset order. SQL column names come from the fixed column set. */
public record DateQuery(@Nullable Column field, @Nullable Instant from, @Nullable Instant until,
        @Nullable Column sort, boolean ascending) {

    public enum Column {
        CREATED("created_at"), UPDATED("updated_at"), OCCURRED("h.occurred_at");

        private final String sql;

        Column(String sql) {
            this.sql = sql;
        }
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

    void appendRange(StringBuilder sql) {
        if (from != null) {
            sql.append(" AND ").append(Objects.requireNonNull(field, "field").sql).append(" >= :dateFrom");
        }
        if (until != null) {
            sql.append(" AND ").append(Objects.requireNonNull(field, "field").sql).append(" < :dateUntil");
        }
    }

    JdbcClient.StatementSpec bindRange(JdbcClient.StatementSpec stmt) {
        if (from != null) {
            stmt = stmt.param("dateFrom", UtcTime.toDb(from));
        }
        if (until != null) {
            stmt = stmt.param("dateUntil", UtcTime.toDb(until));
        }
        return stmt;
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

    /** Narrows the history ({@code h}) to the rows after the one that {@link #bindSeek} binds, in {@link #appendHistoryOrder}. */
    void appendHistorySeek(StringBuilder sql) {
        String cmp = ascending ? " > " : " < ";
        String column = Objects.requireNonNull(sort, "sort").sql;
        // the same bound again as a plain range ("<=" or ">="): the OR form does not narrow an index range by itself, so a deep
        // page would read every newer row; the bound makes the index start at the position
        sql.append(" AND ").append(column).append(ascending ? " >= " : " <= ").append(":dateAfter AND (").append(column)
                .append(cmp).append(":dateAfter OR (").append(column).append(" = :dateAfter AND h.id").append(cmp)
                .append(":dateAfterId))");
    }

    JdbcClient.StatementSpec bindSeek(JdbcClient.StatementSpec stmt, @Nullable Instant after, Object id) {
        if (after != null) {
            stmt = stmt.param("dateAfter", UtcTime.toDb(after));
        }
        return stmt.param("dateAfterId", id);
    }

    /** Orders the history ({@code h}) by the time asked for, then by its number. */
    void appendHistoryOrder(StringBuilder sql) {
        String direction = ascending ? " ASC" : " DESC";
        sql.append(" ORDER BY ").append(Objects.requireNonNull(sort, "sort").sql).append(direction).append(", h.id")
                .append(direction);
    }
}
