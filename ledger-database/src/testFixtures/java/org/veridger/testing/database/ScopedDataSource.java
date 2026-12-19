// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * A {@link DataSource} whose connections all use one schema of the test database, over a pool that many schemas share
 * (the connections of a test JVM are few). The schema is chosen with JDBC {@code Connection.setSchema}, as the product
 * does for its pool ({@code HikariConfig.setSchema}, see {@code DriverDataSources}). It closes nothing: the pool belongs to whoever
 * opened it.
 */
final class ScopedDataSource extends DelegatingDataSource {

    private final String schema;

    ScopedDataSource(DataSource target, String schema) {
        super(target);
        this.schema = schema;
    }

    @NullMarked
    @Override
    public Connection getConnection() throws SQLException {
        return withSchema(super.getConnection());
    }

    @NullMarked
    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return withSchema(super.getConnection(username, password));
    }

    private Connection withSchema(Connection connection) throws SQLException {
        // No catch: the connection is closed again unless it is handed out (JDBC methods declare SQLException).
        boolean ready = false;
        try {
            connection.setSchema(schema);
            ready = true;
            return connection;
        } finally {
            if (!ready) {
                connection.close();
            }
        }
    }
}
