// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * A {@link DataSource} for product code, over a pool of the tests. Its connections are like those of the pool of the product: all use
 * one schema, chosen with JDBC {@code Connection.setSchema}, and then nothing is committed but by a transaction. So a write that lacks
 * its transaction is lost in a test as it is in the product. The pool puts the auto-commit mode back when a connection returns.
 */
@NullMarked
public final class SchemaDataSource extends DelegatingDataSource {

    private final String schema;
    private final boolean autoCommit;

    private SchemaDataSource(DataSource target, String schema, boolean autoCommit) {
        super(target);
        this.schema = schema;
        this.autoCommit = autoCommit;
    }

    public static SchemaDataSource of(DataSource target, String schema) {
        return new SchemaDataSource(target, schema, false);
    }

    /**
     * For the tests of the repositories, whose statements they call one by one: a repository opens no transaction, and without one
     * each statement is committed.
     */
    public static SchemaDataSource committing(DataSource target, String schema) {
        return new SchemaDataSource(target, schema, true);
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
        try {
            connection.setSchema(schema);
            connection.setAutoCommit(autoCommit);
            return connection;
        } catch (SQLException | RuntimeException failure) {
            // the connection is not handed out; a failure to close it is added to the reason
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }
}
