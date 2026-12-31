// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * A transaction on a connection of its own that a test holds open across the work of others, such as to take a lock that the
 * product then waits for. The test says when it commits or rolls back, so the order of the two sides is the order of its
 * statements; closing without either rolls back. Nothing is repeated and every failure reaches the test.
 */
public final class HeldTransaction implements AutoCloseable {

    private final Connection connection;
    private final JdbcClient client;
    private boolean ended;

    private HeldTransaction(Connection connection) {
        this.connection = connection;
        this.client = JdbcClient.create(new SingleConnectionDataSource(connection, true));
    }

    public static HeldTransaction open(DataSource dataSource) throws SQLException {
        return on(dataSource.getConnection());
    }

    /** A transaction on a connection that the test opened; closing the transaction closes it. */
    public static HeldTransaction on(Connection connection) throws SQLException {
        connection.setAutoCommit(false);
        return new HeldTransaction(connection);
    }

    /** The connection of the transaction, for code that takes one; it is not for the test to commit on. */
    public Connection connection() {
        return connection;
    }

    /** A statement of this transaction. */
    public JdbcClient.StatementSpec sql(String sql) {
        return client.sql(sql);
    }

    /** The process id of the server of this transaction, as the views of waiting locks name it. */
    public int backend() {
        return sql("SELECT pg_backend_pid()").query(Integer.class).single();
    }

    public void commit() throws SQLException {
        connection.commit();
        ended = true;
    }

    public void rollback() throws SQLException {
        connection.rollback();
        ended = true;
    }

    @Override
    public void close() throws SQLException {
        try (connection) {
            if (!ended) {
                connection.rollback();
            }
        }
    }
}
