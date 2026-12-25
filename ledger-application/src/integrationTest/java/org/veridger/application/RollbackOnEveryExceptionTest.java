// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.interceptor.TransactionAttribute;
import org.springframework.transaction.interceptor.TransactionAttributeSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.write.BatchService;

/** What the transactions of the services do when they fail. */
@VeridgerKind("INT")
@LedgerServiceTest
@RequiredArgsConstructor
class RollbackOnEveryExceptionTest {

    private final TransactionAttributeSource transactions;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10241")
    @Test
    @DisplayName("a transaction of the product rolls back for a checked exception too")
    void aCheckedExceptionRollsBack() throws NoSuchMethodException {
        TransactionAttribute write = transactions.getTransactionAttribute(
                BatchService.class.getMethod("batch", String.class, String.class, List.class), BatchService.class);
        assertThat(write).isNotNull();
        assertThat(write.rollbackOn(new IOException("the disk is full"))).isTrue();
    }
}
