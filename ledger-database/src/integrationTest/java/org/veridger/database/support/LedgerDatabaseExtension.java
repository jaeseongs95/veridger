// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import org.jspecify.annotations.NullMarked;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;

/**
 * JUnit extension for the database tests. It hands {@link Databases} and the shared, migrated ledger database
 * ({@link LedgerTestContext}) to a test or lifecycle method as parameters. {@link Databases} is made for the test that
 * asks (the store of that test, so what it made is dropped when that test ends, also after a failure). The shared
 * context lives in the root store, is created on first use and is closed by JUnit when the run ends (the context closes
 * its Spring context and drops its database). Before every test the shared context is reset: its clock is at
 * {@link LedgerTestContext#START} and its statement recorder is empty, whatever an earlier test did with them. The tests of one
 * JVM run one after the other (the integration suite runs no test at the same time as another), so the reset never cuts into a
 * running test.
 */
@NullMarked
public final class LedgerDatabaseExtension implements ParameterResolver, BeforeEachCallback {

    private static final ExtensionContext.Namespace NAMESPACE = ExtensionContext.Namespace.create(
            LedgerDatabaseExtension.class);

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext context) {
        Class<?> type = parameter.getParameter().getType();
        return type == LedgerTestContext.class || type == Databases.class;
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext context) {
        if (parameter.getParameter().getType() == Databases.class) {
            return context.getStore(NAMESPACE).computeIfAbsent(Databases.class, type -> new Databases(),
                    Databases.class);
        }
        return context.getRoot().getStore(NAMESPACE).computeIfAbsent(LedgerTestContext.class,
                type -> LedgerTestContext.create(), LedgerTestContext.class);
    }

    @Override
    public void beforeEach(ExtensionContext context) {
        LedgerTestContext shared = context.getRoot().getStore(NAMESPACE).get(LedgerTestContext.class, LedgerTestContext.class);
        if (shared != null) {
            shared.reset();
        }
    }
}
