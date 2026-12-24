// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.veridger.testing.database.LockWaits;

/**
 * A row that writes lock, by its table and the column that names it. It shows the order in which an operation locks its rows
 * without a deadlock that has to be met by chance: the operation is made to wait for one row, and the rows it holds are read then.
 */
public record LockRow(String table, String column, Object value) {

    public static LockRow of(String table, Object id) {
        return new LockRow(table, "id", id);
    }

    private int lock(Scenario s) {
        return s.ctx().jdbc().sql("UPDATE " + table + " SET " + column + " = " + column + " WHERE " + column + " = :value")
                .param("value", value).update();
    }

    /** Whether another connection holds the row. */
    private boolean locked(Scenario s) {
        return s.ctx().jdbc().sql("SELECT 1 FROM " + table + " WHERE " + column + " = :value FOR UPDATE SKIP LOCKED")
                .param("value", value).query(Integer.class).list().isEmpty();
    }

    /**
     * Starts {@code operation}, makes it wait for the row {@code rows.get(heldIndex)} that a second connection holds, and returns
     * the rows that are locked at that moment (read from a third connection with SKIP LOCKED, which skips a row that is
     * locked): the held row and the rows the operation locked before it came to the held one. The operation ends after the
     * second connection commits.
     */
    public static List<LockRow> lockedWhileWaitingFor(Scenario s, List<LockRow> rows, int heldIndex, Runnable operation)
            throws Exception {
        HeldTransaction<Integer> holder = HeldTransaction.start(s.ctx(), () -> rows.get(heldIndex).lock(s));
        int holderPid = holder.awaitHeld();
        Future<?> running = Parallel.start(() -> {
            operation.run();
            return Boolean.TRUE;
        });
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holderPid);
        List<LockRow> locked = Objects.requireNonNull(s.ctx().tx(() -> rows.stream().filter(row -> row.locked(s)).toList()));
        assertThat(holder.release()).as("rows the second connection held").isOne();
        running.get(60, TimeUnit.SECONDS);
        return locked;
    }
}
