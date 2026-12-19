// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.support;

import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchema;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testplatform.database.TestDatabases;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Local PostgreSQL instance used as the ledger database of a tool test, in one of two forms:
 * <ul>
 * <li>{@link #migrated()}: a database of its own copied from the migrated template of the test platform (the real schema files
 * built the template, so nothing is migrated per test), the tables in its schema {@value TestDatabases#SCHEMA};</li>
 * <li>{@link #empty()}: an empty schema of its own in the test database ({@link TestSchema}), with no table.</li>
 * </ul>
 * The test reads the rows the tool wrote through {@link #rows}; column names are the lower-case names of PostgreSQL.
 * {@link #close()} drops the database or the schema.
 */
public final class TestLedgerDatabase implements AutoCloseable {

    private final Runnable drop;
    private final String schemaName;
    private final DataSource dataSource;
    private final JdbcTemplate jdbc;

    private TestLedgerDatabase(ClonedDatabase copy) {
        this(copy::close, copy.schema(), new SchemaDataSource(copy.owner(), copy.schema()));
    }

    private TestLedgerDatabase(TestSchema schema) {
        this(schema::close, schema.name(), schema.dataSource());
    }

    private TestLedgerDatabase(Runnable drop, String schemaName, DataSource dataSource) {
        this.drop = drop;
        this.schemaName = schemaName;
        this.dataSource = dataSource;
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** A new database with the whole ledger schema, copied from the migrated template. */
    public static TestLedgerDatabase migrated() {
        return new TestLedgerDatabase(TestDatabases.shared().newDatabase());
    }

    /** A new, empty schema (no table; the schema files are not migrated). */
    public static TestLedgerDatabase empty() {
        return new TestLedgerDatabase(TestDatabase.shared().newSchema());
    }

    /** The owner account's connections, every connection using the schema of this database. */
    public DataSource dataSource() {
        return dataSource;
    }

    /** The name of the schema of the tables. */
    public String schemaName() {
        return schemaName;
    }

    /** The rows of an ANSI query (the column names are the lower-case names of PostgreSQL). */
    public List<Map<String, @Nullable Object>> rows(String sql, @Nullable Object... arguments) {
        return jdbc.queryForList(sql, arguments);
    }

    /** Runs an ANSI DML statement (the test changes a row the product would never change) and returns the row count. */
    public int update(String sql, @Nullable Object... arguments) {
        return jdbc.update(sql, arguments);
    }

    /** Drops the database or the schema with everything in it. */
    @Override
    public void close() {
        drop.run();
    }
}
