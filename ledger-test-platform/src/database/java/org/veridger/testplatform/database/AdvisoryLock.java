// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * An advisory lock of the session of {@code connection} that the test JVMs share. It is held in a try-with-resources statement, so a
 * release that fails is added to the failure of the work and never takes its place.
 */
record AdvisoryLock(Connection connection, long key) implements AutoCloseable {

    /** Waits for the lock and holds it. */
    static AdvisoryLock acquire(Connection connection, long key) throws SQLException {
        try (PreparedStatement acquire = connection.prepareStatement("SELECT pg_advisory_lock(?)")) {
            acquire.setLong(1, key);
            acquire.execute();
        }
        return new AdvisoryLock(connection, key);
    }

    /** Whether the lock was free; the session then holds it, and the caller closes an {@code AdvisoryLock} of the same key. */
    static boolean isAcquiredAtOnce(Connection connection, long key) throws SQLException {
        try (PreparedStatement acquire = connection.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
            acquire.setLong(1, key);
            try (ResultSet row = acquire.executeQuery()) {
                requireRow(row);
                return row.getBoolean(1);
            }
        }
    }

    /** Moves to the first row of a query that always has one. */
    static void requireRow(ResultSet row) throws SQLException {
        if (!row.next()) {
            throw new SQLException("the query returned no row");
        }
    }

    @Override
    public void close() throws SQLException {
        try (PreparedStatement release = connection.prepareStatement("SELECT pg_advisory_unlock(?)")) {
            release.setLong(1, key);
            release.execute();
        }
    }
}
