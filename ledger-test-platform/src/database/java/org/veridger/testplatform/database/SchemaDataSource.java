// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * A {@link DataSource} whose connections all use one schema, chosen with JDBC {@code Connection.setSchema} as the product does for its
 * pool ({@code HikariConfig.setSchema}).
 */
@NullMarked
public final class SchemaDataSource extends DelegatingDataSource {

    private final String schema;

    public SchemaDataSource(DataSource target, String schema) {
        super(target);
        this.schema = schema;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return withSchema(super.getConnection());
    }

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
