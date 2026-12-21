// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import com.zaxxer.hikari.HikariDataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testplatform.database.ClonedDatabase;
import org.veridger.testplatform.database.SchemaDataSource;
import org.veridger.testplatform.database.TestDatabases;
import org.veridger.testing.database.TestSchema;

/**
 * The factory of fresh databases for one test, on the PostgreSQL of the test PC:
 * <ul>
 * <li>a migrated database of its own, copied from the template of the test platform ({@link #newDatabase()}), or one at an earlier
 *     schema version for the tests of an upgrade ({@link #newDatabaseAt(int)}): a copy takes a fraction of a migration;
 * <li>an empty schema of its own ({@link #newSchema()}) for the tests of the migration itself and of the schema rules, which apply
 *     the schema files by hand.
 * </ul>
 * What this factory made is dropped when it is closed, which the JUnit extension does at the end of the test that asked for it;
 * whatever a failing test leaves is dropped by the shutdown hook of the test JVM and by the sweep of the next run.
 */
public final class Databases implements AutoCloseable {

    private final List<TestSchema> schemas = new ArrayList<>();
    private final List<String> reserved = new ArrayList<>();
    private final List<ClonedDatabase> copies = new ArrayList<>();
    private final List<UpgradeSchema> upgrades = new ArrayList<>();

    /** A migrated database of its own, copied from the template; dropped by {@link #close()}. */
    public ClonedDatabase newDatabase() {
        ClonedDatabase copy = TestDatabases.shared().newDatabase();
        copies.add(copy);
        return copy;
    }

    /** A database of its own with the schema files up to the version {@code last} applied; dropped by {@link #close()}. */
    public ClonedDatabase newDatabaseAt(int last) {
        ClonedDatabase copy = TestDatabases.shared().newDatabaseAt(last);
        copies.add(copy);
        return copy;
    }

    /** The tables that the shipped files up to the version {@code last} made, for a test of an upgrade; dropped by {@link #close()}. */
    public UpgradeSchema schemaAt(int last) {
        UpgradeSchema schema = UpgradeSchema.at(last);
        upgrades.add(schema);
        return schema;
    }

    /** The owner account's connections to the tables of {@code copy} (the schema of the template). */
    public static DataSource tablesOf(ClonedDatabase copy) {
        return new SchemaDataSource(copy.owner(), Objects.requireNonNull(copy.schema(), "copy schema"));
    }

    /** The test database of this JVM. */
    public TestDatabase database() {
        return TestDatabase.shared();
    }

    /** A new, empty schema, dropped by {@link #close()}. */
    public TestSchema newSchema() {
        TestSchema schema = database().newSchema();
        schemas.add(schema);
        return schema;
    }

    /**
     * A schema name that no other test uses, for a schema that the code under test creates (the product's
     * {@code ledger.schema.name}); the schema is dropped by {@link #close()} when it exists.
     */
    public String reserveSchemaName() {
        String name = database().reserveSchemaName();
        reserved.add(name);
        return name;
    }

    /**
     * A data source on a new, empty schema (the shared pool of the owner account, every connection in the schema). The schema
     * is kept with the others and dropped by {@link #close()}, like one of {@link #newSchema()}.
     */
    public DataSource newDataSource() {
        TestSchema schema = database().newSchema();
        schemas.add(schema);
        return schema.dataSource();
    }

    /** A pool whose sessions run in {@code zone}; the caller closes it. */
    public HikariDataSource newPool(String zone) {
        return database().newPool(zone);
    }

    @Override
    public void close() {
        for (ClonedDatabase copy : copies) {
            copy.close();
        }
        copies.clear();
        for (UpgradeSchema upgrade : upgrades) {
            upgrade.close();
        }
        upgrades.clear();
        for (TestSchema schema : schemas) {
            schema.close();
        }
        schemas.clear();
        for (String name : reserved) {
            database().drop(name);
        }
        reserved.clear();
    }
}
