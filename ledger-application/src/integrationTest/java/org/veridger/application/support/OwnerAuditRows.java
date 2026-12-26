// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/** The audit rows of the owner's operations, and the counter that numbers them. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class OwnerAuditRows {

    /** The details of the audit rows of {@code operation} in the order they were written; an empty text for a row without one. */
    public static List<String> details(LedgerAppContext ctx, String operation) {
        return ctx.jdbc()
                .sql("SELECT COALESCE(detail, '') FROM owner_audit WHERE operation = :operation ORDER BY id")
                .param("operation", operation).query((row, _) -> row.getString(1)).list();
    }

    /**
     * Holds the row of the counter {@code OWNER_AUDIT} without writing it, so that operations that wait for it get it in the order
     * in which they came ({@link HeldTransaction#commitBeforeBoth}).
     */
    public static HeldTransaction<Integer> holdCounter(LedgerAppContext ctx) {
        return HeldTransaction.start(ctx, () -> ctx.jdbc()
                .sql("SELECT name FROM id_counter WHERE name = 'OWNER_AUDIT' FOR UPDATE").query(String.class).list().size());
    }
}
