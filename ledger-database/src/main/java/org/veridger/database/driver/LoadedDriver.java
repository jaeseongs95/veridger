// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.veridger.domain.error.InfrastructureException;

/**
 * The one attempt of a Spring context to load the registered driver, and its outcome: the loaded driver or the reason it could
 * not be loaded. The first that asks in a context makes the attempt ({@link DriverRegisteredCondition}, evaluated for every
 * configuration class that carries it and in both configuration phases, or the {@code registeredDriver} bean of
 * {@link LedgerDataSourceConfiguration} in a program without that condition); every later question in the same context gets
 * the same outcome, so the jar is read and the driver loaded once per context, and a failed load is not tried again.
 *
 * <p>The outcome is a singleton of the bean factory of that context, under {@link #BEAN_NAME}, and owns the driver: it closes
 * it once, when the bean factory destroys its singletons (the context is closed, or its refresh failed). Nothing else closes the
 * driver; the {@code registeredDriver} bean hands it out without a destroy method of its own. A singleton registered from
 * outside gets no destruction callback by itself ({@code SingletonBeanRegistry#registerSingleton}), so it is also registered as
 * a disposable bean of the registry ({@link DefaultSingletonBeanRegistry#registerDisposableBean}), which the bean factory of
 * every Spring application context is.
 *
 * <p>Why a singleton of the bean factory and not a field: a condition is made by Spring with {@code new} for every evaluation and
 * runs before any bean exists, and a test makes many contexts in one JVM, so the outcome has to belong to the context that asked
 * and end with it. A context is refreshed by one thread, so the look-up and the registration need no lock of their own.
 */
final class LoadedDriver implements DisposableBean {

    /** The name of the outcome among the singletons of a bean factory. */
    static final String BEAN_NAME = "org.veridger.database.driver.loadedDriver";

    private final @Nullable RegisteredDriver driver;
    private final @Nullable InfrastructureException failure;
    private boolean closed;

    private LoadedDriver(@Nullable RegisteredDriver driver, @Nullable InfrastructureException failure) {
        this.driver = driver;
        this.failure = failure;
    }

    /**
     * The outcome of this bean factory: the one that is there, or the outcome of {@code load}, which is then kept for the bean
     * factory (also when it failed with an {@link InfrastructureException}) and closed with it.
     *
     * @throws IllegalStateException when the bean factory cannot destroy what it holds (no Spring application context has such)
     */
    static LoadedDriver of(ConfigurableListableBeanFactory beanFactory, Supplier<RegisteredDriver> load) {
        if (beanFactory.getSingleton(BEAN_NAME) instanceof LoadedDriver kept) {
            return kept;
        }
        if (!(beanFactory instanceof DefaultSingletonBeanRegistry registry)) {
            throw new IllegalStateException("the bean factory " + beanFactory.getClass().getName()
                    + " cannot close a driver it holds");
        }
        LoadedDriver outcome;
        try {
            outcome = new LoadedDriver(load.get(), null);
        } catch (InfrastructureException e) {
            outcome = new LoadedDriver(null, e);
        }
        beanFactory.registerSingleton(BEAN_NAME, outcome);
        registry.registerDisposableBean(BEAN_NAME, outcome);
        return outcome;
    }

    /** Whether the driver was loaded. */
    boolean loaded() {
        return driver != null;
    }

    /**
     * The loaded driver, owned by this outcome (the caller does not close it).
     *
     * @throws InfrastructureException the failure of the one attempt, DRIVER_NOT_CONFIGURED or DRIVER_INVALID
     */
    RegisteredDriver require() {
        if (driver == null) {
            throw Objects.requireNonNull(failure, "an outcome holds a driver or a failure");
        }
        return driver;
    }

    /** Closes the driver, once; called by the bean factory when it destroys its singletons. */
    @Override
    public void destroy() {
        if (driver != null && !closed) {
            closed = true;
            driver.close();
        }
    }
}
