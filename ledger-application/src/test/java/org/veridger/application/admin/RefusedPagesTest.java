// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;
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
        PlatformTransactionManager transactions = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(@Nullable TransactionDefinition definition) {
                steps.add(Objects.requireNonNull(definition).isReadOnly() ? "begin read only" : "begin");
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {
                steps.add("commit");
            }

            @Override
            public void rollback(TransactionStatus status) {
                steps.add("rollback");
            }
        };
        ProxyFactory proxy = new ProxyFactory(new RefusedPages());
        proxy.addAdvice(new TransactionInterceptor((TransactionManager) transactions, new AnnotationTransactionAttributeSource()));
        RefusedPages pages = (RefusedPages) proxy.getProxy();

        pages.read(() -> steps.add("first page"));
        pages.readAndSave(() -> steps.add("second page"));

        assertThat(steps).containsExactly("begin read only", "first page", "commit", "begin", "second page", "commit");
    }
}
