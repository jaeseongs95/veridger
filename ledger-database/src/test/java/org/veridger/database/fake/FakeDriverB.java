// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.fake;

/**
 * Second driver of the jar: must never be initialized when only {@link FakeDriverA} is registered. Its initialization fails, so
 * a loader that initializes it (as a scan of the services of the jar would) fails the description instead of leaving a mark in
 * the JVM; loading the class without initializing it (ClassLoader.loadClass) still works.
 */
public final class FakeDriverB extends BaseFakeDriver {

    static {
        refuse();
    }

    public FakeDriverB() {
    }

    private static void refuse() {
        throw new IllegalStateException("FakeDriverB was initialised although only FakeDriverA is registered");
    }
}
