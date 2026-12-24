// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * The one load attempt of a bean factory ({@link LoadedDriver}): made once, kept with its outcome, closed once with the bean
 * factory, and separate for every bean factory.
 */
@VeridgerKind("UNIT")
class LoadedDriverTest {

    /** A load that counts its calls and answers with {@code answer}. */
    private static Supplier<RegisteredDriver> counting(AtomicInteger calls, Supplier<RegisteredDriver> answer) {
        return () -> {
            calls.incrementAndGet();
            return answer.get();
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7564")
    @Test
    @DisplayName("a loaded driver is loaded once per bean factory, handed to every later question, and closed exactly once when the bean factory destroys its singletons")
    void aLoadedDriverIsLoadedOnceAndClosedOnce() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        RegisteredDriver driver = mock(RegisteredDriver.class);
        AtomicInteger calls = new AtomicInteger();

        LoadedDriver first = LoadedDriver.of(beanFactory, counting(calls, () -> driver));
        LoadedDriver second = LoadedDriver.of(beanFactory, counting(calls, () -> driver));

        assertThat(calls).hasValue(1);
        assertThat(second).isSameAs(first);
        assertThat(first.loaded()).isTrue();
        assertThat(first.require()).isSameAs(driver);
        verify(driver, never()).close();

        beanFactory.destroySingletons();
        first.destroy();

        verify(driver, times(1)).close();
        assertThat(beanFactory.containsSingleton(LoadedDriver.BEAN_NAME)).as("the bean factory let go of the outcome").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7565")
    @Test
    @DisplayName("a failed load is kept as the outcome: it is not tried again in the same bean factory, and every question gets the same failure")
    void aFailedLoadIsNotRetried() {
        DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
        InfrastructureException refused = new InfrastructureException(InfrastructureCode.DRIVER_INVALID,
                List.of("digest mismatch"));
        AtomicInteger calls = new AtomicInteger();
        Supplier<RegisteredDriver> failing = counting(calls, () -> {
            throw refused;
        });

        LoadedDriver first = LoadedDriver.of(beanFactory, failing);
        LoadedDriver second = LoadedDriver.of(beanFactory, failing);

        assertThat(calls).hasValue(1);
        assertThat(second).isSameAs(first);
        assertThat(first.loaded()).isFalse();
        assertThatThrownBy(first::require).isSameAs(refused);
        assertThatThrownBy(second::require).isSameAs(refused);
        beanFactory.destroySingletons();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7566")
    @Test
    @DisplayName("every bean factory has its own attempt: a second context loads its own driver and closing one closes only its own")
    void everyBeanFactoryHasItsOwnAttempt() {
        DefaultListableBeanFactory one = new DefaultListableBeanFactory();
        DefaultListableBeanFactory other = new DefaultListableBeanFactory();
        RegisteredDriver first = mock(RegisteredDriver.class);
        RegisteredDriver second = mock(RegisteredDriver.class);

        assertThat(LoadedDriver.of(one, () -> first).require()).isSameAs(first);
        assertThat(LoadedDriver.of(other, () -> second).require()).isSameAs(second);

        one.destroySingletons();
        verify(first).close();
        verify(second, never()).close();
        other.destroySingletons();
        verify(second).close();
    }
}
