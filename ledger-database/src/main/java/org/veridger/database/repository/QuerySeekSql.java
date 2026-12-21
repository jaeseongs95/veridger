// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

/** Shared compile-time keyset seek and sort SQL clauses reused by item query repositories. */
final class QuerySeekSql {

    static final String SEEK_CREATED_DESC =
            " AND created_at <= :dateAfter AND (created_at < :dateAfter OR (created_at = :dateAfter AND id < :dateAfterId))";
    static final String SEEK_CREATED_ASC =
            " AND created_at >= :dateAfter AND (created_at > :dateAfter OR (created_at = :dateAfter AND id > :dateAfterId))";
    static final String SEEK_UPDATED_DESC =
            " AND updated_at <= :dateAfter AND (updated_at < :dateAfter OR (updated_at = :dateAfter AND id < :dateAfterId))";
    static final String SEEK_UPDATED_ASC =
            " AND updated_at >= :dateAfter AND (updated_at > :dateAfter OR (updated_at = :dateAfter AND id > :dateAfterId))";
    static final String ORDER_CREATED_DESC = " ORDER BY created_at DESC, id DESC";
    static final String ORDER_CREATED_ASC = " ORDER BY created_at ASC, id ASC";
    static final String ORDER_UPDATED_DESC = " ORDER BY updated_at DESC, id DESC";
    static final String ORDER_UPDATED_ASC = " ORDER BY updated_at ASC, id ASC";

    private QuerySeekSql() {
    }
}
