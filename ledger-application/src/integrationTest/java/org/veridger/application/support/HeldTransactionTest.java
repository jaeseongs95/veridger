// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The guard of {@link HeldTransaction} that keeps a race test from an order that the database does not promise. */
@VeridgerKind("INT")
@LedgerServiceTest
class HeldTransactionTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10287")
    @Test
    @DisplayName("two operations are not queued behind a transaction that wrote a row: it is rolled back, and neither operation starts")
    void nothingIsQueuedBehindAWriter(Scenario s) {
        String task = s.newTask("held").id();
        long version = s.task(task).version();
        HeldTransaction<Integer> writer = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("UPDATE task SET version = version + 1 WHERE id = :id").param("id", task).update());
        AtomicInteger started = new AtomicInteger();

        assertThatThrownBy(() -> writer.commitBeforeBoth(started::incrementAndGet, started::incrementAndGet))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("wrote a row");

        assertThat(started).hasValue(0);
        assertThat(s.task(task).version()).isEqualTo(version);
    }
}
