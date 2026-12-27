// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The transactions that the pages of refused operations are read in, with the interceptor that Spring puts around the service. */
@VeridgerKind("UNIT")
class RefusedPagesTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8035")
    @Test
    @DisplayName("the page of a refusal is read in one transaction that cannot write, and only a page that saves gets one that can")
    void aPageIsReadInOneTransaction() {
        List<String> steps = new ArrayList<>();
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        TransactionStatus open = mock(TransactionStatus.class);
        when(transactions.getTransaction(any())).thenAnswer(begin -> {
            steps.add(begin.<TransactionDefinition>getArgument(0).isReadOnly() ? "begin read only" : "begin");
            return open;
        });
        doAnswer(_ -> steps.add("commit")).when(transactions).commit(open);
        ProxyFactory proxy = new ProxyFactory(new RefusedPages());
        proxy.addAdvice(new TransactionInterceptor((TransactionManager) transactions, new AnnotationTransactionAttributeSource()));
        RefusedPages pages = (RefusedPages) proxy.getProxy();

        pages.read(() -> steps.add("first page"));
        pages.readAndSave(() -> steps.add("second page"));

        assertThat(steps).containsExactly("begin read only", "first page", "commit", "begin", "second page", "commit");
    }
}
