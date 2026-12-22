// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testing.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.pool.HikariPool.PoolInitializationException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Local PostgreSQL instance used as the database for tests. H2 is not a test database.
 *
 * <ul>
 * <li>One small pool of the owner account per test JVM ({@link #pool()}, at most {@value #SHARED_POOL_SIZE}
 *     connections) is shared by every test and every cached Spring context, so that the connections of one test JVM stay
 *     within 10: the shared pool, the pool of the application account ({@value #APP_POOL_SIZE}),
 *     and {@value #EXTRA_POOL_SIZE} for one pool of a test of its own (a session in another time zone).
 * <li>Every test class or context works in a schema of its own ({@link #newSchema()}, or a name reserved with
 *     {@link #reserveSchemaName()} that the product's migrator creates through {@code ledger.schema.name}). A schema is
 *     dropped when its test ends; whatever is left when the JVM ends is dropped by a shutdown hook, and the schemas of
 *     an interrupted earlier run are dropped when the database is first used ({@link #sweep}).
 * <li>The application account ({@link #appPool()}) is never replaced by the owner account: when it cannot log in the
 *     test that needs it fails with a message that names the property.
 * </ul>
 * A password is read from its file by {@link TestDatabaseSettings}; this class only hands it to the pools.
 */
public final class TestDatabase {

    /** Connections of the shared pool of the owner account. */
    public static final int SHARED_POOL_SIZE = 6;
    /** Connections of the pool of the application account. */
    public static final int APP_POOL_SIZE = 2;
    /** Connections left for one pool that a test opens itself ({@link #newPool}). */
    public static final int EXTRA_POOL_SIZE = 2;

    /** The name of a test schema: {@code t}, the UTC creation time to the second, {@code _}, eight hex digits. */
    private static final Pattern SCHEMA_NAME = Pattern.compile("t(\\d{14})_[0-9a-f]{8}");
    private static final Pattern PLAIN_IDENTIFIER = Pattern.compile("[a-z][a-z0-9_]{0,62}");
    private static final Pattern ACCOUNT_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,29}");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    private enum SchemaDdl {
        CREATE_SCHEMA("DO $$ BEGIN EXECUTE format('CREATE SCHEMA %I', current_setting('ledger.schema')); END $$"),
        DROP_SCHEMA_CASCADE("DO $$ BEGIN EXECUTE format('DROP SCHEMA %I CASCADE', current_setting('ledger.schema')); END $$"),
        DROP_SCHEMA_IF_EXISTS_CASCADE("DO $$ BEGIN EXECUTE format('DROP SCHEMA IF EXISTS %I CASCADE', "
                + "current_setting('ledger.schema')); END $$"),
        CREATE_VERSION_PROBE_TABLE("DO $$ BEGIN EXECUTE format('CREATE TABLE %I.%I (version INTEGER)', "
                + "current_setting('ledger.schema'), current_setting('ledger.table')); END $$"),
        GRANT_SCHEMA_USAGE("DO $$ BEGIN EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', "
                + "current_setting('ledger.schema'), current_setting('ledger.grantee')); END $$"),
        REVOKE_SCHEMA_USAGE("DO $$ BEGIN EXECUTE format('REVOKE USAGE ON SCHEMA %I FROM %I', "
                + "current_setting('ledger.schema'), current_setting('ledger.grantee')); END $$"),
        GRANT_TABLE_SELECT("DO $$ BEGIN EXECUTE format('GRANT SELECT ON %I.%I TO %I', "
                + "current_setting('ledger.schema'), current_setting('ledger.table'), current_setting('ledger.grantee')); END $$"),
        REVOKE_TABLE_SELECT("DO $$ BEGIN EXECUTE format('REVOKE SELECT ON %I.%I FROM %I', "
                + "current_setting('ledger.schema'), current_setting('ledger.table'), current_setting('ledger.grantee')); END $$");

        private final String sql;

        SchemaDdl(String sql) {
            this.sql = sql;
        }
    }
    /** A schema older than this belongs to a run that ended without dropping it. */
    public static final Duration LEFTOVER_AGE = Duration.ofHours(2);
    /** How long the sweep waits for a lock of a leftover: a schema that is locked longer is in use and stays. */
    private static final String SWEEP_LOCK_TIMEOUT = "1s";
    /** The SQLSTATE of PostgreSQL for a lock that was not free within {@code lock_timeout} (lock_not_available). */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    private static final Logger LOG = LoggerFactory.getLogger(TestDatabase.class);
    private static final TestDatabase SHARED = new TestDatabase(TestDatabaseSettings.fromSystemProperties());

    private final TestDatabaseSettings settings;
    private final AtomicInteger poolNumber = new AtomicInteger();
    private final SecureRandom random = new SecureRandom();
    private final Set<String> schemas = ConcurrentHashMap.newKeySet();
    private final Object lock = new Object();
    private @Nullable HikariDataSource pool;
    private @Nullable HikariDataSource appPool;
    private boolean closed;
    private boolean hookInstalled;

    public TestDatabase(TestDatabaseSettings settings) {
        this.settings = settings;
    }

    /** The database of this test JVM, configured by the system properties of the build. */
    public static TestDatabase shared() {
        return SHARED;
    }

    public TestDatabaseSettings settings() {
        return settings;
    }

    // ---- pools --------------------------------------------------------------------------------------------------

    /**
     * The shared pool of the owner account; sessions run in UTC. The pool belongs to this database, which closes it when the
     * test JVM ends: it is handed out as a plain {@link DataSource}, with nothing to close.
     */
    public DataSource pool() {
        synchronized (lock) {
            requireOpen();
            if (pool == null) {
                pool = open(settings.user(), settings.ownerPassword().orElse(null), SHARED_POOL_SIZE, "UTC",
                        TestDatabaseSettings.USER_PROPERTY);
                installHook();
                sweep(LEFTOVER_AGE);
            }
            return pool;
        }
    }

    /**
     * A pool of the owner account of its own whose sessions run in {@code zone} (an ANSI {@code SET TIME ZONE} per
     * connection); the caller closes it. At most {@value #EXTRA_POOL_SIZE} connections: the connection budget of the
     * test JVM has room for one such pool.
     */
    public HikariDataSource newPool(String zone) {
        pool();
        return open(settings.user(), settings.ownerPassword().orElse(null), EXTRA_POOL_SIZE, zone,
                TestDatabaseSettings.USER_PROPERTY);
    }

    /**
     * The shared pool of the application account (the least-privilege login). Like {@link #pool()} it belongs to this
     * database and is handed out as a plain {@link DataSource}.
     *
     * @throws IllegalStateException naming {@code ledger.test.app-user} when that account cannot log in; the owner
     *         account is never used instead
     */
    public DataSource appPool() {
        synchronized (lock) {
            requireOpen();
            if (appPool == null) {
                appPool = open(settings.appUser(), settings.appPassword().orElse(null), APP_POOL_SIZE, "UTC",
                        TestDatabaseSettings.APP_USER_PROPERTY);
                installHook();
            }
            return appPool;
        }
    }

    /**
     * The pool configuration of an account (public for the test of the credentials; nothing is connected here).
     *
     * @throws java.time.DateTimeException when {@code zone} is not the id of a time zone
     */
    public static HikariConfig config(TestDatabaseSettings settings, String account, @Nullable String password, int size,
            String zone) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(settings.url());
        config.setUsername(account);
        if (password != null) {
            config.setPassword(password);
        }
        config.setMaximumPoolSize(size);
        config.setMinimumIdle(0);
        // SET TIME ZONE takes no parameter; the id of a zone has no quote
        config.setConnectionInitSql("SET TIME ZONE '" + ZoneId.of(zone).getId() + "'; SET synchronous_commit = off");
        config.setPoolName("ledger-test-" + account);
        return config;
    }

    private HikariDataSource open(String account, @Nullable String password, int size, String zone, String property) {
        HikariConfig config = config(settings, account, password, size, zone);
        config.setPoolName(config.getPoolName() + "-" + poolNumber.incrementAndGet());
        try {
            return new HikariDataSource(config);
        } catch (PoolInitializationException e) {
            throw new IllegalStateException("the test database cannot be used: account '" + account + "' (test property "
                    + property + ") cannot connect to " + settings.url() + " (" + TestDatabaseSettings.URL_PROPERTY
                    + "): " + reasonOf(e), e);
        }
    }

    private static String reasonOf(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        String sqlState = cause instanceof SQLException sql && sql.getSQLState() != null ? " SQLState " + sql.getSQLState()
                : "";
        return cause.getClass().getSimpleName() + sqlState + ": " + cause.getMessage();
    }

    // ---- schemas ------------------------------------------------------------------------------------------------

    /** A schema name that no other test uses and the JVM will drop at its end (the schema itself is not created). */
    public String reserveSchemaName() {
        return reserveSchemaName(Instant.now());
    }

    /** As {@link #reserveSchemaName()} with the creation time {@code at} in the name (the test of the sweep). */
    public String reserveSchemaName(Instant at) {
        String name = "t" + STAMP.format(at) + "_" + HexFormat.of().formatHex(randomBytes());
        schemas.add(name);
        return name;
    }

    private byte[] randomBytes() {
        byte[] bytes = new byte[4];
        random.nextBytes(bytes);
        return bytes;
    }

    /** A new, empty schema of its own; {@link TestSchema#close()} drops it. */
    public TestSchema newSchema() {
        return create(reserveSchemaName());
    }

    /** As {@link #newSchema()} with the creation time {@code at} in the name (the test of the sweep makes an old one). */
    public TestSchema newSchema(Instant at) {
        return create(reserveSchemaName(at));
    }

    /** Creates the schema {@code name} (reserved before) and returns its handle. */
    TestSchema create(String name) {
        createSchema(requireSchemaName(name));
        return new TestSchema(this, name);
    }

    /**
     * Drops the schema and everything in it; nothing happens when it does not exist. A failure is not swallowed.
     * The test JVMs of a run sweep the same leftovers at the same time: the existence is decided by the drop itself
     * ({@code IF EXISTS}, after it holds the lock of the schema), not by a look before it that another JVM can outdate.
     *
     * @throws IllegalStateException when the database refuses the drop
     */
    public void drop(String name) {
        requireSchemaName(name);
        dropSchema(name, true);
        schemas.remove(name);
    }

    /** Whether the schema exists in the test database. */
    public boolean exists(String name) {
        try (Connection connection = pool().getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet found = meta.getSchemas(null, name)) {
                while (found.next()) {
                    if (name.equals(found.getString("TABLE_SCHEM"))) {
                        return true;
                    }
                }
                return false;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot look for the schema " + name + " in the test database", e);
        }
    }

    /** The names of the test schemas (the name pattern of this class) that exist in the test database. */
    public List<String> testSchemas() {
        List<String> found = new ArrayList<>();
        try (Connection connection = pool().getConnection(); ResultSet all = connection.getMetaData().getSchemas()) {
            while (all.next()) {
                String name = all.getString("TABLE_SCHEM");
                if (SCHEMA_NAME.matcher(name).matches()) {
                    found.add(name);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot list the schemas of the test database", e);
        }
        return found;
    }

    /**
     * Drops the test schemas that are older than {@code age} and not actively locked or referenced by another session:
     * the leftovers of a run that ended without dropping them. A younger or active schema may belong to a test that is
     * running and stays. The sessions are read again before each drop, and the drop itself gives up when another session
     * holds a lock in the schema, so a schema that a session begins to use in between stays too. Returns the dropped names.
     *
     * @throws IllegalStateException when the sessions that use a schema cannot be told: then nothing is dropped, since a
     *         schema of a run that is going on could not be told from a leftover
     */
    public List<String> sweep(Duration age) {
        Instant limit = Instant.now().minus(age);
        List<String> dropped = new ArrayList<>();
        for (String name : testSchemas()) {
            Matcher stamp = SCHEMA_NAME.matcher(name);
            if (stamp.matches() && createdAt(stamp.group(1)).isBefore(limit)
                    && !activeSchemasOfOtherSessions(pool()).contains(name) && dropUnlessLocked(name)) {
                dropped.add(name);
            }
        }
        if (!dropped.isEmpty()) {
            LOG.warn("dropped {} test schemas of an earlier run: {}", dropped.size(), dropped);
        }
        return dropped;
    }

    /** Drops the leftover {@code name}; false when another session holds a lock in it. */
    private boolean dropUnlessLocked(String name) {
        try {
            inTransaction(pool(), connection -> {
                setLocalConfig(connection, "lock_timeout", SWEEP_LOCK_TIMEOUT);
                execute(connection, SchemaDdl.DROP_SCHEMA_IF_EXISTS_CASCADE, name, null, null);
            });
        } catch (SQLException e) {
            if (LOCK_NOT_AVAILABLE.equals(e.getSQLState())) {
                LOG.info("the old test schema {} is locked by another session and stays", name);
                return false;
            }
            throw new IllegalStateException("the test database refused to drop the leftover schema " + name, e);
        }
        schemas.remove(name);
        return true;
    }

    /** The test schemas that another session locks or names in a running query; a failure to read them is thrown. */
    static Set<String> activeSchemasOfOtherSessions(DataSource pool) {
        Set<String> active = new java.util.HashSet<>();
        try (Connection connection = pool.getConnection()) {
            try (PreparedStatement locked = connection.prepareStatement(
                    "SELECT DISTINCT n.nspname FROM pg_locks l "
                            + "JOIN pg_class c ON c.oid = l.relation "
                            + "JOIN pg_namespace n ON n.oid = c.relnamespace "
                            + "WHERE l.pid <> pg_backend_pid() AND n.nspname LIKE 't%'");
                    ResultSet rs = locked.executeQuery()) {
                while (rs.next()) {
                    active.add(rs.getString(1));
                }
            }
            try (PreparedStatement queries = connection.prepareStatement(
                    "SELECT query FROM pg_stat_activity WHERE pid <> pg_backend_pid() AND state <> 'idle' AND query IS NOT NULL");
                    ResultSet rs = queries.executeQuery()) {
                while (rs.next()) {
                    Matcher m = SCHEMA_NAME.matcher(rs.getString(1));
                    while (m.find()) {
                        active.add(m.group());
                    }
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot tell the test schemas that other sessions use: nothing is swept", e);
        }
        return active;
    }

    private static Instant createdAt(String digits) {
        try {
            return java.time.LocalDateTime.parse(digits, DateTimeFormatter.ofPattern("yyyyMMddHHmmss")).toInstant(
                    ZoneOffset.UTC);
        } catch (DateTimeParseException e) {
            throw new IllegalStateException("not a test schema time: " + digits, e);
        }
    }

    private static String requireSchemaName(String name) {
        if (!SCHEMA_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("not the name of a test schema: " + name);
        }
        return name;
    }

    private static String requireIdentifier(String label, @Nullable String name) {
        if (name == null || !PLAIN_IDENTIFIER.matcher(name).matches()) {
            throw new IllegalArgumentException("not a plain " + label + " name: " + name);
        }
        return name;
    }

    private static String requireAccountName(@Nullable String account) {
        if (account == null || !ACCOUNT_NAME.matcher(account).matches()) {
            throw new IllegalArgumentException("not a plain account name: " + account);
        }
        return account.toLowerCase(java.util.Locale.ROOT);
    }

    /** Creates a schema with the owner account using transaction-local identifier binding. */
    public void createSchema(String name) {
        runDdl(SchemaDdl.CREATE_SCHEMA, "create schema " + name, requireIdentifier("schema", name), null, null);
    }

    /** Drops a schema (with CASCADE) using the owner account and transaction-local identifier binding. */
    public void dropSchema(String name, boolean ifExists) {
        SchemaDdl ddl = ifExists ? SchemaDdl.DROP_SCHEMA_IF_EXISTS_CASCADE : SchemaDdl.DROP_SCHEMA_CASCADE;
        runDdl(ddl, "drop schema " + name, requireIdentifier("schema", name), null, null);
    }

    /** Creates a single-column probe table {@code schema.table (version INTEGER)} with the owner account. */
    public void createVersionProbeTable(String schema, String table) {
        runDdl(SchemaDdl.CREATE_VERSION_PROBE_TABLE, "create table " + schema + "." + table,
                requireIdentifier("schema", schema), requireIdentifier("table", table), null);
    }

    /** Grants {@code USAGE} on {@code schema} to {@code account} with the owner account. */
    public void grantSchemaUsage(String schema, String account) {
        runDdl(SchemaDdl.GRANT_SCHEMA_USAGE, "grant usage on schema " + schema + " to " + account,
                requireIdentifier("schema", schema), null, requireAccountName(account));
    }

    /** Revokes {@code USAGE} on {@code schema} from {@code account} with the owner account. */
    public void revokeSchemaUsage(String schema, String account) {
        runDdl(SchemaDdl.REVOKE_SCHEMA_USAGE, "revoke usage on schema " + schema + " from " + account,
                requireIdentifier("schema", schema), null, requireAccountName(account));
    }

    /** Grants {@code SELECT} on {@code schema.table} to {@code account} with the owner account. */
    public void grantTableSelect(String schema, String table, String account) {
        runDdl(SchemaDdl.GRANT_TABLE_SELECT, "grant select on " + schema + "." + table + " to " + account,
                requireIdentifier("schema", schema), requireIdentifier("table", table), requireAccountName(account));
    }

    /** Revokes {@code SELECT} on {@code schema.table} from {@code account} with the owner account. */
    public void revokeTableSelect(String schema, String table, String account) {
        runDdl(SchemaDdl.REVOKE_TABLE_SELECT, "revoke select on " + schema + "." + table + " from " + account,
                requireIdentifier("schema", schema), requireIdentifier("table", table), requireAccountName(account));
    }

    private void runDdl(SchemaDdl ddl, String action, String schema, @Nullable String table, @Nullable String grantee) {
        try {
            inTransaction(pool(), connection -> execute(connection, ddl, schema, table, grantee));
        } catch (SQLException e) {
            throw new IllegalStateException("the test database refused to " + action, e);
        }
    }

    private static void execute(Connection connection, SchemaDdl ddl, String schema, @Nullable String table,
            @Nullable String grantee) throws SQLException {
        setLocalConfig(connection, "ledger.schema", schema);
        if (table != null) {
            setLocalConfig(connection, "ledger.table", table);
        }
        if (grantee != null) {
            setLocalConfig(connection, "ledger.grantee", grantee);
        }
        try (PreparedStatement statement = connection.prepareStatement(ddl.sql)) {
            statement.execute();
        }
    }

    /** Statements of one transaction. */
    @FunctionalInterface
    interface SqlWork {

        void run(Connection connection) throws SQLException;
    }

    /**
     * Runs {@code work} in one transaction on a connection of {@code pool}. The first failure is thrown and a failed rollback is
     * added to it.
     * The pool puts the auto-commit mode back when the connection is returned.
     */
    static void inTransaction(DataSource pool, SqlWork work) throws SQLException {
        try (Connection connection = pool.getConnection()) {
            connection.setAutoCommit(false);
            try {
                work.run(connection);
                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
    }

    private static void setLocalConfig(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT set_config(?, ?, true)")) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.execute();
        }
    }

    /** Whether the pools are open (a context that closes at the end of the JVM does not drop through a closed pool). */
    public boolean isOpen() {
        synchronized (lock) {
            return !closed;
        }
    }

    // ---- end of the JVM -----------------------------------------------------------------------------------------

    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("the test database support is already closed (the JVM is ending)");
        }
    }

    private void installHook() {
        if (!hookInstalled) {
            hookInstalled = true;
            Runtime.getRuntime().addShutdownHook(new Thread(this::shutDown, "ledger-test-database-shutdown"));
        }
    }

    /** Drops the schemas that are still there, then closes the pools: one hook, so the order is fixed. */
    private void shutDown() {
        synchronized (lock) {
            if (pool != null) {
                for (String name : List.copyOf(schemas)) {
                    try {
                        drop(name);
                    } catch (IllegalStateException e) {
                        LOG.warn("the test schema {} could not be dropped at the end of the test JVM; the next run sweeps it",
                                name, e);
                    }
                }
                pool.close();
            }
            if (appPool != null) {
                appPool.close();
            }
            closed = true;
        }
    }

    /** The data source of a schema over {@code base}: every connection uses the schema (JDBC {@code setSchema}). */
    public static DataSource scoped(DataSource base, String schema) {
        return new ScopedDataSource(base, schema);
    }
}
