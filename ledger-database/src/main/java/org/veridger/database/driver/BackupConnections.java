// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.driver;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Properties;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;

/**
 * One read-only connection to a copy of a ledger database that the operator restored from a backup (another database than the
 * ledger, with an account and a password that the operator gives for one run and that are never stored). It is opened with the
 * registered driver, loaded for this read alone and closed after it, so the copy is reached exactly as the ledger is (the same
 * product, the same driver jar) and no pool or connection outlives the read. The connection is set read-only and leaves
 * auto-commit, so the whole read is one transaction that the driver may mark read-only (PostgreSQL: {@code setReadOnly(true)}
 * with auto-commit off starts the transactions {@code READ ONLY}, so the copy refuses a write); the transaction is rolled back
 * at the end whatever happened. Nothing of the read is written to the copy.
 *
 * <p>Why a connection of its own and not a pool (principle 3.9): the copy is genuinely a second database that one owner command
 * reads once, with credentials known only when that command runs; a pool would hold the password and connections for nothing.
 */
public final class BackupConnections {

    /** What the read does with the connection. */
    @FunctionalInterface
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private BackupConnections() {
    }

    /**
     * Runs the work on one read-only connection to the copy and returns its answer. The password is used for the connection
     * and not kept; the caller wipes the array after the read.
     *
     * @param schema the schema of the ledger in the copy, or {@code null} for the default schema of the account
     *
     * @throws InfrastructureException DRIVER_NOT_CONFIGURED or DRIVER_INVALID when the registered driver cannot be loaded or
     *         does not accept the URL; SCHEMA_DATABASE_UNREACHABLE when the copy refuses the connection or the read (the URL in
     *         the arguments has no password)
     */
    public static <T> T read(DriverLoader loader, DriverRegistration registration, String url, String account,
            char[] password, String schema, Work<T> work) {
        try (RegisteredDriver registered = loader.load(registration)) {
            EmbeddedDatabaseRefusal.require(url, registered.driver().getClass().getName());
            registered.requireAccepts(url);
            Properties properties = new Properties();
            properties.setProperty("user", account);
            if (password != null) {
                // ceiling: the JDBC driver takes the password as a String, so one copy lives until the read ends
                properties.setProperty("password", String.valueOf(password));
            }
            try (Connection connection = registered.driver().connect(url, properties)) {
                return readOnly(connection, schema, work);
            } catch (SQLException e) {
                // the message of the driver may name the account, never the password; the URL is printed without one
                throw new InfrastructureException(InfrastructureCode.SCHEMA_DATABASE_UNREACHABLE,
                        List.of(RegisteredDriver.sanitize(url), e.getClass().getSimpleName()), e);
            }
        }
    }

    private static <T> T readOnly(Connection connection, String schema, Work<T> work) throws SQLException {
        connection.setReadOnly(true);
        connection.setAutoCommit(false);
        T result;
        try {
            if (schema != null) {
                connection.setSchema(SchemaHistoryRepository.fold(connection.getMetaData(), schema));
            }
            result = work.run(connection);
        } catch (SQLException e) {
            rollbackSuppressing(connection, e);
            throw e;
        } catch (RuntimeException e) {
            rollbackSuppressing(connection, e);
            throw e;
        }
        connection.rollback();
        return result;
    }

    private static void rollbackSuppressing(Connection connection, Exception primary) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            primary.addSuppressed(rollbackFailure);
        }
    }
}
