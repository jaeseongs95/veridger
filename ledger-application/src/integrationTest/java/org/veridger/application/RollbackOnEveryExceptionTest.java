// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAttribute;
import org.springframework.transaction.interceptor.TransactionAttributeSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchService;

/** What the transactions of the services do when they fail. */
@VeridgerKind("INT")
@LedgerServiceTest
@RequiredArgsConstructor
class RollbackOnEveryExceptionTest {

    private final TransactionAttributeSource transactions;
    private final ApplicationContext context;

    /** A write that is done when a checked exception ends it. */
    @Transactional
    static class FullDisk {

        public void save(Scenario s) throws IOException {
            s.newTask("written before the disk was full");
            assertThat(tasks(s)).as("the task is written in the transaction").isEqualTo(1);
            throw new IOException("the disk is full");
        }
    }

    private static int tasks(Scenario s) {
        return s.ctx().jdbc().sql("SELECT COUNT(*) FROM task WHERE project_id = :project").param("project", s.projectId())
                .query(Integer.class).single();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10241")
    @Test
    @DisplayName("a transaction of the product rolls back for a checked exception too")
    void aCheckedExceptionRollsBack() throws NoSuchMethodException {
        TransactionAttribute write = transactions.getTransactionAttribute(
                BatchService.class.getMethod("batch", String.class, String.class, List.class), BatchService.class);
        assertThat(write).isNotNull();
        assertThat(write.rollbackOn(new IOException("the disk is full"))).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10256")
    @Test
    @DisplayName("a write that a checked exception ends leaves no row in the database")
    void aCheckedExceptionLeavesNoRow(Scenario s) {
        // the container puts the transaction around it as around every service
        FullDisk service = (FullDisk) context.getAutowireCapableBeanFactory().initializeBean(new FullDisk(), "fullDisk");

        assertThatThrownBy(() -> service.save(s)).isInstanceOf(IOException.class);

        assertThat(tasks(s)).isZero();
    }
}
