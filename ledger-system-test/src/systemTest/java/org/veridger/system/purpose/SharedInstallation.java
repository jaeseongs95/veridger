// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system.purpose;

import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;
import org.junit.jupiter.api.extension.ExtensionContext.Store;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.jupiter.api.extension.TestInstanceFactoryContext;
import org.junit.jupiter.api.extension.TestInstancePreConstructCallback;
import org.veridger.system.InstalledProduct;

/**
 * Gives the test classes of the purposes, and the others that need no installation of their own, the installed product: one
 * installation for all of them in a test JVM, made for the first class that asks and closed by the store of JUnit after the last
 * test. The classes may run at the same time, because they share nothing in it:
 *
 * <ul>
 * <li>each works in projects of its own; the server refuses a project whose ID is taken, so two classes cannot share one unseen;</li>
 * <li>each has sessions of its own, and its owner signs in with a browser of its own ({@link Ledger#of});</li>
 * <li>none changes a setting of the whole installation. A test that has to do so needs an installation of its own.</li>
 * </ul>
 */
public final class SharedInstallation implements TestInstancePreConstructCallback, ParameterResolver {

    /** Installs before the constructor is called: a host that cannot hold the installation skips the class, as an assumption does. */
    @Override
    public void preConstructTestInstance(TestInstanceFactoryContext factory, ExtensionContext context) {
        store(context).computeIfAbsent(InstalledProduct.class, _ -> install());
    }

    @Override
    public boolean supportsParameter(ParameterContext parameter, ExtensionContext context) {
        return parameter.getParameter().getType() == InstalledProduct.class;
    }

    @Override
    public Object resolveParameter(ParameterContext parameter, ExtensionContext context) {
        return store(context).computeIfAbsent(InstalledProduct.class, _ -> install());
    }

    private static Store store(ExtensionContext context) {
        return context.getRoot().getStore(Namespace.create(SharedInstallation.class));
    }

    private static InstalledProduct install() {
        try {
            return InstalledProduct.install();
        } catch (RuntimeException failure) {
            // the assumption about the host among them, which has to reach JUnit as it is
            throw failure;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while the product was installed", interrupted);
        } catch (Exception failure) {
            throw new IllegalStateException("the product could not be installed", failure);
        }
    }
}
