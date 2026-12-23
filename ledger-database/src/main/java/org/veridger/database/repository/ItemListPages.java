// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.domain.value.MaxRows;

/**
 * The orders of the lists of issues, specifications and tasks: by the time of their creation or of their last change, the newest or
 * the oldest first. An order gives the end of a page statement, which follows the last condition of the list, as a fixed text.
 */
enum ItemListPages {

    NEWEST_CREATED(" ORDER BY created_at DESC, id DESC", " AND created_at <= :dateAfter AND (created_at < :dateAfter "
            + "OR (created_at = :dateAfter AND id < :dateAfterId)) ORDER BY created_at DESC, id DESC"),
    OLDEST_CREATED(" ORDER BY created_at ASC, id ASC", " AND created_at >= :dateAfter AND (created_at > :dateAfter "
            + "OR (created_at = :dateAfter AND id > :dateAfterId)) ORDER BY created_at ASC, id ASC"),
    NEWEST_CHANGED(" ORDER BY updated_at DESC, id DESC", " AND updated_at <= :dateAfter AND (updated_at < :dateAfter "
            + "OR (updated_at = :dateAfter AND id < :dateAfterId)) ORDER BY updated_at DESC, id DESC"),
    OLDEST_CHANGED(" ORDER BY updated_at ASC, id ASC", " AND updated_at >= :dateAfter AND (updated_at > :dateAfter "
            + "OR (updated_at = :dateAfter AND id > :dateAfterId)) ORDER BY updated_at ASC, id ASC");

    /** The last row of a page: its time in the order of the list, and its id. */
    record Seek(Instant at, String id) {
    }

    /** The end of the statement of the first page. */
    final String first;
    /** The end of the statement of a page that starts after a row. */
    final String after;

    ItemListPages(String first, String after) {
        this.first = first;
        this.after = after;
    }

    /**
     * The order that {@code order} asks for.
     *
     * @param item what the list holds, as a refusal names it
     * @throws IllegalArgumentException when the order is by a time that the items do not have
     */
    static ItemListPages of(String item, DateQuery order) {
        return switch (Objects.requireNonNull(order.sort(), "sort")) {
            case CREATED -> order.ascending() ? OLDEST_CREATED : NEWEST_CREATED;
            case UPDATED -> order.ascending() ? OLDEST_CHANGED : NEWEST_CHANGED;
            case OCCURRED -> throw new IllegalArgumentException("unsupported " + item + " sort column: " + order.sort());
        };
    }

    /**
     * The conditions of a range of dates on {@code field}, with the parameters of {@link DateQuery#bindItemRange}. The text depends
     * on which ends are given, never on their values.
     */
    static String range(DateQuery.@Nullable Column field, boolean from, boolean until) {
        if (field == DateQuery.Column.CREATED) {
            return (from ? " AND created_at >= :createdFrom" : "") + (until ? " AND created_at < :createdUntil" : "");
        }
        if (field == DateQuery.Column.UPDATED) {
            return (from ? " AND updated_at >= :updatedFrom" : "") + (until ? " AND updated_at < :updatedUntil" : "");
        }
        return "";
    }

    /** Binds the row limit (one row more than {@code maxRows}, which tells whether there is a next page) and the row to start after. */
    static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec page, DateQuery order, MaxRows maxRows, @Nullable Seek seek) {
        JdbcClient.StatementSpec limited = page.param("row_count", maxRows.value() + 1);
        return seek == null ? limited : order.bindSeek(limited, seek.at(), seek.id());
    }
}
