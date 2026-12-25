// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jspecify.annotations.NullMarked;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The statements of a test on the database of the product code. The product code gets connections that commit nothing by themselves,
 * as in the product ({@link SchemaDataSource}); a statement of a test takes part in the transaction that the test has opened, and
 * without one it is committed at once.
 *
 * @param client       the client whose statements these are, for a helper that takes one
 * @param transactions the transactions of {@link #inTransaction}
 */
public record TestSql(JdbcClient client, TransactionOperations transactions) {

    public static TestSql on(DataSource dataSource) {
        return new TestSql(client(dataSource), new TransactionTemplate(new DataSourceTransactionManager(dataSource)));
    }

    public static JdbcClient client(DataSource dataSource) {
        return JdbcClient.create(new Committing(dataSource));
    }

    public static JdbcTemplate template(DataSource dataSource) {
        return new JdbcTemplate(new Committing(dataSource));
    }

    public JdbcClient.StatementSpec sql(String sql) {
        return client.sql(sql);
    }

    /** Writes through the repositories of the product, which open no transaction themselves. */
    public void inTransaction(Runnable work) {
        transactions.executeWithoutResult(_ -> work.run());
    }

    /** The same for work with a result, as the next number of a counter. */
    public <T> T inTransaction(Supplier<T> work) {
        return Objects.requireNonNull(transactions.execute(_ -> work.get()));
    }

    /** The connection of the transaction of the thread, else one that commits each statement. */
    @NullMarked
    private static final class Committing extends DelegatingDataSource {

        private final DataSource product;

        private Committing(DataSource product) {
            super(new TransactionAwareDataSourceProxy(product));
            this.product = product;
        }

        @Override
        public Connection getConnection() throws SQLException {
            Connection connection = super.getConnection();
            if (!TransactionSynchronizationManager.hasResource(product)) {
                connection.setAutoCommit(true);
            }
            return connection;
        }
    }
}
