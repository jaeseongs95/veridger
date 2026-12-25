// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.support;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Objects;
import javax.sql.DataSource;
import lombok.Getter;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testplatform.database.TestDatabases;
import org.veridger.testplatform.database.TestSql;

/**
 * Local PostgreSQL instance used as the ledger database for a CLI test, in one of three forms:
 * <ul>
 * <li>{@link #migrated()}: a database of its own copied from the migrated template of the test platform (the real schema files
 * built the template, so nothing is migrated per test), the tables in its schema {@value TestDatabases#SCHEMA};</li>
 * <li>{@link #oneFileBehind()}: the same without the newest schema file, for the tests of a command that has a file to apply but
 * whose subject is not the migration of an empty schema;</li>
 * <li>{@link #empty()}: an empty schema of its own in the test database ({@link TestSchema}), for the tests of the migration and
 * of {@code setup} that build the tables themselves.</li>
 * </ul>
 * The test reads and adjusts rows through {@link #jdbc()}; column names are the lower-case names of PostgreSQL.
 * {@link #close()} drops the database or the schema.
 */
public final class TestLedgerDatabase implements AutoCloseable {

    private final @Nullable ClonedDatabase copy;
    private final @Nullable TestSchema schema;
    /** The owner account's connections, every connection using the schema of this database. */
    @Getter
    private final DataSource dataSource;
    /** The owner-account {@link JdbcClient} scoped to this database or schema. */
    @Getter
    private final JdbcClient jdbc;

    private TestLedgerDatabase(@Nullable ClonedDatabase copy, @Nullable TestSchema schema) {
        this.copy = copy;
        this.schema = schema;
        this.dataSource = copy != null ? new SchemaDataSource(copy.owner(), Objects.requireNonNull(copy.schema()))
                : Objects.requireNonNull(schema).dataSource();
        this.jdbc = TestSql.client(dataSource);
    }

    /** A new database with the whole ledger schema, copied from the migrated template. */
    public static TestLedgerDatabase migrated() {
        return new TestLedgerDatabase(TestDatabases.shared().newDatabase(), null);
    }

    /** A new database with the ledger schema as it was before the newest schema file, copied from the template of that version. */
    public static TestLedgerDatabase oneFileBehind() {
        int newest = MigrationFile.latestVersion(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
        return new TestLedgerDatabase(TestDatabases.shared().newDatabaseAt(newest - 1), null);
    }

    /** A new, empty schema (no table; the schema files are not migrated). */
    public static TestLedgerDatabase empty() {
        return new TestLedgerDatabase(null, TestDatabase.shared().newSchema());
    }

    /** The name of the schema of the tables. */
    public String schemaName() {
        return copy != null ? Objects.requireNonNull(copy.schema()) : Objects.requireNonNull(schema).name();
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
        return TestSql.template(applicationDataSource(true));
    }

    /**
     * The connections of the application account to this schema, as the check of {@code setup} uses them. With {@code letIn}
     * the account is let into the schema first ({@code USAGE}, the step an operator does with the tools of the DBMS); without
     * it the account is as a new installation has it before the operator did that step.
     */
    public DataSource applicationDataSource(boolean letIn) {
        if (letIn) {
            if (copy != null) {
                allowUsage(Objects.requireNonNull(copy.schema()), appAccount());
            } else {
                Objects.requireNonNull(schema).allowUsage(appAccount());
            }
        }
        return copy != null ? new SchemaDataSource(copy.app(), Objects.requireNonNull(copy.schema()))
                : TestDatabase.scoped(TestDatabase.shared().appPool(), Objects.requireNonNull(schema).name());
    }

    /** Revokes schema {@code USAGE} from {@code grantee} on this database or schema. */
    public void revokeUsage(String grantee) {
        changeUsage(schemaName(), grantee, false);
    }

    private void allowUsage(String targetSchema, String grantee) {
        changeUsage(targetSchema, grantee, true);
    }

    private void changeUsage(String targetSchema, String grantee, boolean grant) {
        String statement = grant
                ? "DO $$ BEGIN EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', "
                        + "current_setting('ledger.schema'), current_setting('ledger.grantee')); END $$"
                : "DO $$ BEGIN EXECUTE format('REVOKE USAGE ON SCHEMA %I FROM %I', "
                        + "current_setting('ledger.schema'), current_setting('ledger.grantee')); END $$";
        try (Connection connection = dataSource.getConnection()) {
            boolean previous = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                setConfig(connection, "ledger.schema", targetSchema);
                setConfig(connection, "ledger.grantee", grantee.toLowerCase(java.util.Locale.ROOT));
                try (PreparedStatement ddl = connection.prepareStatement(statement)) {
                    ddl.execute();
                }
                connection.commit();
            } catch (SQLException failure) {
                connection.rollback();
                throw failure;
            } finally {
                connection.setAutoCommit(previous);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(
                    "failed to " + (grant ? "grant" : "revoke") + " schema usage for " + grantee, failure);
        }
    }

    private static void setConfig(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT set_config(?, ?, true)")) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.execute();
        }
    }

    /** Drops the database or the schema with everything in it. */
    @Override
    public void close() {
        if (copy != null) {
            copy.close();
        } else {
            Objects.requireNonNull(schema).close();
        }
    }
}
