// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

/**
 * The rows of the test database that a cleanup reaches without asking whose they are, as resources of
 * {@code @ResourceLock}. The test classes of a JVM share one database and run side by side: a test that runs such a cleanup, or
 * that revokes everything, holds the resource alone; a test that only makes such rows holds it for reading.
 */
public final class StoredRows {

    /** The OAuth clients, codes and connections. */
    public static final String OAUTH = "stored OAuth rows of the test database";

    /** The sessions of the admin web. */
    public static final String ADMIN_SESSIONS = "stored admin sessions of the test database";

    private StoredRows() {
    }
}
