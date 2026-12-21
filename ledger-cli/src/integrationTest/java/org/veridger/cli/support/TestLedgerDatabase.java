// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.support;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testplatform.database.TestDatabases;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Local PostgreSQL instance used as the ledger database for a CLI test, in one of two forms:
 * <ul>
 * <li>{@link #migrated()}: a database of its own copied from the migrated template of the test platform (the real schema files
 * built the template, so nothing is migrated per test), the tables in its schema {@value TestDatabases#SCHEMA};</li>
 * <li>{@link #empty()}: an empty schema of its own in the test database ({@link TestSchema}), for the tests of the migration and
 * of {@code setup} that build the tables themselves.</li>
 * </ul>
 * The test reads the rows the CLI wrote through {@link #rows}; column names are the lower-case names of PostgreSQL.
 * {@link #close()} drops the database or the schema.
 */
public final class TestLedgerDatabase implements AutoCloseable {

    private final ClonedDatabase copy;
    private final TestSchema schema;
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;

    private TestLedgerDatabase(ClonedDatabase copy, TestSchema schema) {
        this.copy = copy;
        this.schema = schema;
        this.dataSource = copy != null ? new SchemaDataSource(copy.owner(), copy.schema()) : schema.dataSource();
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** A new database with the whole ledger schema, copied from the migrated template. */
    public static TestLedgerDatabase migrated() {
        return new TestLedgerDatabase(TestDatabases.shared().newDatabase(), null);
    }

    /** A new, empty schema (no table; the schema files are not migrated). */
    public static TestLedgerDatabase empty() {
        return new TestLedgerDatabase(null, TestDatabase.shared().newSchema());
    }

    /** The owner account's connections, every connection using the schema of this database. */
    public DataSource dataSource() {
        return dataSource;
    }

    /** The name of the schema of the tables. */
    public String schemaName() {
        return copy != null ? copy.schema() : schema.name();
    }

    /** The JDBC URL of the database that holds the schema (a command that opens its own connection is given it). */
    public String url() {
        return copy != null ? copy.url() : TestDatabase.shared().settings().url();
    }

    /** The application account of the tests ({@code ledger.test.app-user}): the account the CLI grants rights to. */
    public String appAccount() {
        return TestDatabases.shared().settings().appUser();
    }

    /**
     * A JDBC template that connects to this schema as the application account (the least-privilege login of the tests;
     * the operator makes that account with the tools of the DBMS, the tests do not create one: the owner account may not).
     * The account is let into the schema ({@code USAGE}, the step the grant template leaves to the operator); what it may do
     * in the tables is only what the grant template gave it ({@code migrate --app-account}). The rights vanish with the
     * database or the schema.
     */
    public JdbcTemplate asAppAccount() {
        return new JdbcTemplate(applicationDataSource(true));
    }

    /**
     * The connections of the application account to this schema, as the check of {@code setup} uses them. With {@code letIn}
     * the account is let into the schema first ({@code USAGE}, the step an operator does with the tools of the DBMS); without
     * it the account is as a new installation has it before the operator did that step.
     */
    public DataSource applicationDataSource(boolean letIn) {
        if (letIn) {
            if (copy != null) {
                allowUsage(copy.schema(), appAccount());
            } else {
                schema.allowUsage(appAccount());
            }
        }
        return copy != null ? new SchemaDataSource(copy.app(), copy.schema())
                : TestDatabase.scoped(TestDatabase.shared().appPool(), schema.name());
    }

    private void allowUsage(String targetSchema, String grantee) {
        try (Connection connection = dataSource.getConnection()) {
            boolean previous = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                setConfig(connection, "ledger.schema", targetSchema);
                setConfig(connection, "ledger.grantee", grantee.toLowerCase(java.util.Locale.ROOT));
                try (PreparedStatement grant = connection.prepareStatement(
                        "DO $$ BEGIN EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', "
                                + "current_setting('ledger.schema'), current_setting('ledger.grantee')); END $$")) {
                    grant.execute();
                }
                connection.commit();
            } catch (SQLException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(previous);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("failed to grant schema usage to " + grantee, failure);
        }
    }

    private static void setConfig(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT set_config(?, ?, true)")) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.execute();
        }
    }

    /** The rows of an ANSI query (the column names are the lower-case names of PostgreSQL). */
    public List<Map<String, Object>> rows(String sql, Object... arguments) {
        return jdbc.queryForList(sql, arguments);
    }

    /** Runs an ANSI DML statement (the test changes a row the product would never change) and returns the row count. */
    public int update(String sql, Object... arguments) {
        return jdbc.update(sql, arguments);
    }

    /** Drops the database or the schema with everything in it. */
    @Override
    public void close() {
        if (copy != null) {
            copy.close();
        } else {
            schema.close();
        }
    }
}
