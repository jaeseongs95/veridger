// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import com.zaxxer.hikari.HikariDataSource;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;

/**
 * A database of the test instance that one test, test class or Spring context owns: a copy of the migrated template
 * ({@link TestDatabases#newDatabase()}) or an empty database ({@link TestDatabases#newEmptyDatabase()}). Its pools open when they are first asked for;
 * {@link #close()} closes them and drops the database. Only the owner account and the application account may connect to it.
 */
public final class ClonedDatabase implements AutoCloseable {

    /** Connections of the pool of the owner account. */
    public static final int OWNER_POOL_SIZE = 4;
    /** Connections of the pool of the application account. */
    public static final int APP_POOL_SIZE = 2;
    /** Connections of a pool of its own that a test opens ({@link #newOwnerPool(String)}). */
    public static final int EXTRA_POOL_SIZE = 2;

    private final TestDatabases databases;
    private final String name;
    private final @Nullable String schema;
    private final Object lock = new Object();
    private @Nullable HikariDataSource ownerPool;
    private @Nullable HikariDataSource appPool;
    /** Every pool that was opened, for {@link #close()}. */
    private final List<HikariDataSource> pools = new ArrayList<>();
    private boolean closed;

    ClonedDatabase(TestDatabases databases, String name, @Nullable String schema) {
        this.databases = databases;
        this.name = name;
        this.schema = schema;
    }

    /** The name of the database. */
    public String name() {
        return name;
    }

    /** The JDBC URL of the database. */
    public String url() {
        return databases.settings().urlOf(name);
    }

    /**
     * The schema that holds the tables of the product ({@link TestDatabases#SCHEMA}) in a copy of the template; {@code null} in an
     * empty database, which has none.
     */
    public @Nullable String schema() {
        return schema;
    }

    /** The pool of the owner account (sessions in UTC). Do not close it: {@link #close()} does. */
    public DataSource owner() {
        synchronized (lock) {
            requireOpen();
            HikariDataSource pool = ownerPool;
            if (pool == null) {
                DatabaseSettings settings = databases.settings();
                pool = closedAtTheEnd(Pools.open(settings, name, settings.user(), settings.ownerPassword().orElse(null),
                        OWNER_POOL_SIZE, DatabaseSettings.USER_PROPERTY));
                ownerPool = pool;
            }
            return pool;
        }
    }

    /**
     * The pool of the application account (the least-privilege login; sessions in UTC). The account may connect, and sees what the
     * test grants it. Do not close it: {@link #close()} does.
     *
     * @throws IllegalStateException naming {@code ledger.test.app-user} when that account cannot log in; the owner is never used instead
     */
    public DataSource app() {
        synchronized (lock) {
            requireOpen();
            HikariDataSource pool = appPool;
            if (pool == null) {
                DatabaseSettings settings = databases.settings();
                pool = closedAtTheEnd(Pools.open(settings, name, settings.appUser(), settings.appPassword().orElse(null),
                        APP_POOL_SIZE, DatabaseSettings.APP_USER_PROPERTY));
                appPool = pool;
            }
            return pool;
        }
    }

    /**
     * A pool of the owner account of its own whose sessions run in the time zone {@code zone} (the tests of the session time zone), at
     * most {@value #EXTRA_POOL_SIZE} connections. The caller may close it; {@link #close()} closes it at the latest.
     */
    public HikariDataSource newOwnerPool(String zone) {
        synchronized (lock) {
            requireOpen();
            DatabaseSettings settings = databases.settings();
            return closedAtTheEnd(Pools.open(settings, name, settings.user(), settings.ownerPassword().orElse(null), EXTRA_POOL_SIZE,
                    DatabaseSettings.USER_PROPERTY, zone));
        }
    }

    HikariDataSource closedAtTheEnd(HikariDataSource pool) {
        pools.add(pool);
        return pool;
    }

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("the test database " + name + " is closed");
        }
    }

    /** Closes the pools and drops the database, also when one of them fails. Closing twice does nothing. */
    @Override
    public void close() {
        List<Runnable> steps = new ArrayList<>();
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            pools.forEach(pool -> steps.add(pool::close));
        }
        steps.add(() -> databases.drop(this));
        Closing.runAll(steps);
    }
}
