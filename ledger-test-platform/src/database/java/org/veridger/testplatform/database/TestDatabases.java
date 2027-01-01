// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.testplatform.database;

import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.sql.DataSource;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaProperties;

/**
 * The databases of the tests of one JVM on the test PostgreSQL instance.
 *
 * <p>The schema files of the product are applied once, to a template database whose name carries the digest of the files
 * ({@code <base>_tpl_<digest>}); every test, test class or Spring context then gets a database of its own copied from it
 * ({@code CREATE DATABASE ... TEMPLATE}, {@link #newDatabase()}), which takes a fraction of the time the migration takes. The template
 * outlives the run: the next run with the same schema files copies it at once, and a change of a file makes a new one. The test JVMs
 * of a run build a missing template under one advisory lock, so it is built once. The databases are named after the base database of
 * the settings ({@code <base>_...}) and need the owner account to be allowed to create databases.
 *
 * <p>A copy is dropped when its owner closes it; what is left when the JVM ends is dropped by a shutdown hook, and the copies of an
 * interrupted earlier run, the templates of other schema files and an unfinished template build are dropped when the instance is
 * first used ({@link #sweep}).
 */
@Slf4j
public final class TestDatabases {

    /** The schema of the product's tables in the template and in every copy. */
    public static final String SCHEMA = "ledger";
    /** A copy older than this belongs to a run that ended without dropping it. */
    public static final Duration LEFTOVER_AGE = Duration.ofHours(2);
    /** Connections of the pool of the owner account on the base database (the statements that make and drop databases). */
    static final int ADMIN_POOL_SIZE = 2;
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    @Getter
    private final DatabaseSettings settings;
    private final Pattern clonePattern;
    private final Pattern templatePattern;
    private final Pattern versionTemplatePattern;
    private final Pattern buildPattern;
    private final SecureRandom random = new SecureRandom();
    private final Set<String> open = ConcurrentHashMap.newKeySet();
    private final Object lock = new Object();
    /** Set by {@link #shutDown} under {@link #lock}: the copies are dropped and the pool is closed. */
    private boolean closed;
    private @Nullable HikariDataSource admin;
    private @Nullable String template;
    private final Map<Integer, String> versionTemplates = new HashMap<>();
    /** The shutdown hook of these databases; {@code null} until the pool is opened here, and again once they are closed. */
    private @Nullable Thread hook;

    public TestDatabases(DatabaseSettings settings) {
        this(settings, null);
    }

    /** With a pool of the owner account that is open already; {@code null}: opened when first needed. */
    TestDatabases(DatabaseSettings settings, @Nullable HikariDataSource admin) {
        this.settings = settings;
        this.admin = admin;
        String base = Pattern.quote(settings.baseDatabase());
        this.clonePattern = Pattern.compile(base + "_c(\\d{14})_[0-9a-f]{8}");
        this.templatePattern = Pattern.compile(base + "_tpl_[0-9a-f]{12}");
        this.versionTemplatePattern = Pattern.compile(base + "_tpv(\\d{1,4})_([0-9a-f]{12})");
        this.buildPattern = Pattern.compile(base + "_(?:tpb|tpw\\d{1,4})_[0-9a-f]{12}");
    }

    /** Made when it is first asked for: a small test has no settings of a test instance. */
    private static final class Shared {

        private static final TestDatabases DATABASES = new TestDatabases(DatabaseSettings.fromSystemProperties());
    }

    /** The databases of this test JVM, configured by the system properties of the build. */
    public static TestDatabases shared() {
        return Shared.DATABASES;
    }

    // ---- copies --------------------------------------------------------------------------------------------------

    /** A database of its own with the schema of the product, copied from the template (built first when it is missing). */
    public ClonedDatabase newDatabase() {
        return copyOf(template());
    }

    /**
     * A database of its own with the schema files up to the version {@code last} applied, as a release that shipped those files left it:
     * for the tests of an upgrade. It is copied from a template of that version, built first when it is missing, like the template of
     * every file; the migration history of the copy records the time the template was built.
     */
    public ClonedDatabase newDatabaseAt(int last) {
        if (last < 1 || last >= newestVersion()) {
            throw new IllegalArgumentException("a version between 1 and " + (newestVersion() - 1) + " has a template: " + last);
        }
        String source;
        synchronized (lock) {
            source = versionTemplates.get(last);
            if (source == null) {
                source = ensureTemplate(settings.baseDatabase() + "_tpv" + last + "_" + schemaDigest(last), last);
                versionTemplates.put(last, source);
            }
        }
        return copyOf(source);
    }

    private ClonedDatabase copyOf(String source) {
        return new ClonedDatabase(this, make(name -> createDatabaseFromTemplate(name, source)), SCHEMA);
    }

    /** A database of its own without any table (no schema of the product): for the tests of the migration itself. */
    public ClonedDatabase newEmptyDatabase() {
        return new ClonedDatabase(this, make(this::createEmptyDatabase), null);
    }

    /** Makes a database under a new name with {@code create} and returns the name; a failure leaves no database behind. */
    private String make(Consumer<String> create) {
        String name = newName();
        open.add(name);
        try {
            create.accept(name);
            restrictConnect(name);
        } catch (RuntimeException failure) {
            try {
                dropDatabase(name);
            } catch (RuntimeException dropFailure) {
                failure.addSuppressed(dropFailure);
            }
            open.remove(name);
            throw failure;
        }
        return name;
    }

    /** The name of the template of the schema files on the class path (built when it is missing). */
    public String template() {
        synchronized (lock) {
            String current = template;
            if (current == null) {
                current = ensureTemplate(settings.baseDatabase() + "_tpl_" + schemaDigest(), Integer.MAX_VALUE);
                template = current;
            }
            return current;
        }
    }

    private String newName() {
        byte[] bytes = new byte[4];
        random.nextBytes(bytes);
        return settings.baseDatabase() + "_c" + STAMP.format(LocalDateTime.now(ZoneOffset.UTC)) + "_" + HexFormat.of().formatHex(bytes);
    }

    /**
     * Only the owner and the application account may connect to a database of the tests: the rights on a database are not copied
     * from its template, and a new database lets every account connect.
     */
    private void restrictConnect(String name) {
        String database = requirePlainDatabaseName(name);
        String grantee = settings.appUser().toLowerCase(java.util.Locale.ROOT);
        try (Connection connection = admin().getConnection()) {
            // the pool puts the auto-commit mode back when the connection is returned
            connection.setAutoCommit(false);
            try {
                setLocalConfig(connection, "ledger.database", database);
                setLocalConfig(connection, "ledger.grantee", grantee);
                try (PreparedStatement statement = connection.prepareStatement("""
                        DO $$
                        BEGIN
                          EXECUTE format('REVOKE CONNECT, TEMPORARY ON DATABASE %I FROM PUBLIC', current_setting('ledger.database'));
                          EXECUTE format('GRANT CONNECT ON DATABASE %I TO %I',
                            current_setting('ledger.database'), current_setting('ledger.grantee'));
                        END
                        $$
                        """)) {
                    statement.execute();
                }
                connection.commit();
            } catch (SQLException | RuntimeException failure) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("the test database refused to restrict connect privileges on " + database + ": "
                    + Pools.reasonOf(e), e);
        }
    }

    /**
     * Drops a copy when its context closes. Spring closes contexts from a shutdown hook of its own, which runs at the same time as
     * {@link #shutDown}: once that has dropped the copies and closed the pool, there is nothing left to drop.
     */
    void drop(ClonedDatabase database) {
        synchronized (lock) {
            if (closed) {
                return;
            }
            dropDatabase(database.name());
            open.remove(database.name());
        }
    }

    /**
     * Drops a database of the tests. A session that is still connected (a pool the test did not close) is ended first: an account may
     * end its own sessions, so a session of another account that is still there makes the drop fail, and the failure says so.
     */
    private void dropDatabase(String name) {
        try {
            dropDatabaseIfExists(name, false);
        } catch (IllegalStateException first) {
            try {
                dropDatabaseIfExists(name, true);
            } catch (IllegalStateException forced) {
                forced.addSuppressed(first);
                throw forced;
            }
        }
    }

    // ---- the template --------------------------------------------------------------------------------------------

    /**
     * The template of the schema files on the class path: found by its name, or built under an advisory lock that the test JVMs of a
     * run share, so that one JVM builds it and the others wait and then copy it. It is built under another name and renamed when it is
     * complete, so a template that exists is a complete one.
     */
    private String ensureTemplate(String name, int last) {
        String build = buildName(name);
        try (Connection connection = admin().getConnection()) {
            try (AdvisoryLock _ = AdvisoryLock.acquire(connection, lockKey(name))) {
                if (!databaseExists(connection, name)) {
                    long started = System.nanoTime();
                    dropDatabase(build);
                    createEmptyDatabase(build);
                    migrate(build, last);
                    renameDatabase(build, name);
                    LOG.info("built the test template database {} in {} ms", name, (System.nanoTime() - started) / 1_000_000);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("the test template database " + name + " cannot be made: " + Pools.reasonOf(e), e);
        }
        return name;
    }

    /** The name a template is built under before it is renamed to {@code template}. */
    private static String buildName(String template) {
        return template.replace("_tpl_", "_tpb_").replaceFirst("_tpv(\\d+)_", "_tpw$1_");
    }

    /**
     * Applies the schema files up to the version {@code last} with the product's migrator, as the owner account, into the schema
     * {@link #SCHEMA}. A part of the files is applied from a directory of its own that holds a copy of them, as the release that shipped
     * them would.
     */
    private void migrate(String database, int last) {
        try (HikariDataSource pool = Pools.open(settings, database, settings.user(), settings.ownerPassword().orElse(null), 2,
                DatabaseSettings.USER_PROPERTY)) {
            if (last >= newestVersion()) {
                SchemaServices.migrator(SchemaDataSource.of(pool, SCHEMA),
                        new SchemaProperties(SchemaProperties.DEFAULT_LOCATION, true, SCHEMA), Clock.systemUTC()).migrate();
                return;
            }
            try (SchemaFolder folder = new SchemaFolder(Files.createTempDirectory("ledger-schema-v" + last + "-"))) {
                for (MigrationFile file : shippedFiles()) {
                    if (file.version() <= last) {
                        Files.writeString(folder.directory().resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
                    }
                }
                SchemaServices.migrator(SchemaDataSource.of(pool, SCHEMA),
                        new SchemaProperties(folder.directory().toUri().toString(), true, SCHEMA), Clock.systemUTC()).migrate();
            }
        } catch (IOException e) {
            throw new UncheckedIOException("the schema files up to V" + last + " cannot be copied for the template", e);
        }
    }

    /** The folder of a part of the schema files; closing it removes it with its files. */
    private record SchemaFolder(Path directory) implements AutoCloseable {

        @Override
        public void close() throws IOException {
            try (Stream<Path> files = Files.list(directory)) {
                for (Path file : files.toList()) {
                    Files.delete(file);
                }
            }
            Files.delete(directory);
        }
    }

    private static List<MigrationFile> shippedFiles() {
        return MigrationFile.load(new PathMatchingResourcePatternResolver(), SchemaProperties.DEFAULT_LOCATION);
    }

    /** The version of the newest schema file on the class path. */
    static int newestVersion() {
        return shippedFiles().stream().mapToInt(MigrationFile::version).max().orElse(0);
    }

    /** The first twelve hex digits of the SHA-256 of the versions and digests of the schema files on the class path. */
    static String schemaDigest() {
        return schemaDigest(Integer.MAX_VALUE);
    }

    /** As {@link #schemaDigest()} over the schema files up to the version {@code last}. */
    static String schemaDigest(int last) {
        StringBuilder text = new StringBuilder();
        for (MigrationFile file : shippedFiles()) {
            if (file.version() <= last) {
                text.append(file.version()).append(':').append(file.digest().hex()).append('\n');
            }
        }
        return HexFormat.of().formatHex(sha256(text.toString())).substring(0, 12);
    }

    private static long lockKey(String name) {
        byte[] hash = sha256("ledger-test-template:" + name);
        long key = 0;
        for (int i = 0; i < Long.BYTES; i++) {
            key = (key << 8) | (hash[i] & 0xFF);
        }
        return key;
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("the JDK has no SHA-256", e);
        }
    }

    /**
     * PostgreSQL 15 and later copy a template by writing its pages to the write-ahead log unless told to copy the files; for the small
     * databases of the tests copying the files is the faster of the two (measured on the test PC with PostgreSQL 18: about 290 ms for a
     * copy, a connection and a drop with FILE_COPY, about 390 ms with WAL_LOG, against 1.1 to 1.7 s for the migration it replaces).
     */
    private String copyStrategy() {
        return serverVersion() >= 150_000 ? " STRATEGY = FILE_COPY" : "";
    }

    /**
     * The encoding and the locale of the base database, for a database made from {@code template0}: the template and an empty
     * database collate and compare text as the database the instance was set up with does.
     */
    private String localeOfBase() {
        int version = serverVersion();
        String localeColumn = version >= 170_000 ? "datlocale" : version >= 150_000 ? "daticulocale" : "NULL";
        String providerColumn = version >= 150_000 ? "datlocprovider" : "'c'";
        String sql = "SELECT pg_encoding_to_char(encoding), datcollate, datctype, " + providerColumn + ", " + localeColumn
                + " FROM pg_database WHERE datname = current_database()";
        try (Connection connection = admin().getConnection(); Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery(sql)) {
            AdvisoryLock.requireRow(row);
            StringBuilder clause = new StringBuilder(" ENCODING ").append(literal(row.getString(1)));
            String provider = row.getString(4);
            String locale = row.getString(5);
            if ("b".equals(provider)) {
                clause.append(" LOCALE_PROVIDER builtin BUILTIN_LOCALE ").append(literal(locale));
            } else if ("i".equals(provider)) {
                clause.append(" LOCALE_PROVIDER icu ICU_LOCALE ").append(literal(locale));
            }
            clause.append(" LC_COLLATE ").append(literal(row.getString(2))).append(" LC_CTYPE ").append(literal(row.getString(3)));
            return clause.toString();
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read the encoding and locale of the base test database: " + Pools.reasonOf(e), e);
        }
    }

    private static String literal(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private int serverVersion() {
        try (Connection connection = admin().getConnection(); Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery("SHOW server_version_num")) {
            AdvisoryLock.requireRow(row);
            return Integer.parseInt(row.getString(1));
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read the version of the test PostgreSQL instance: " + Pools.reasonOf(e), e);
        }
    }

    private static boolean databaseExists(Connection connection, String name) throws SQLException {
        try (PreparedStatement query = connection.prepareStatement("SELECT 1 FROM pg_database WHERE datname = ?")) {
            query.setString(1, name);
            try (ResultSet found = query.executeQuery()) {
                return found.next();
            }
        }
    }

    // ---- the base database and the end of the JVM ------------------------------------------------------------------

    /**
     * The pool of the owner account on the base database; the first use sweeps the leftovers of earlier runs. The pool stays owned
     * by this class (closed by {@link #shutDown}): callers borrow connections from it and never close it.
     */
    private DataSource admin() {
        synchronized (lock) {
            HikariDataSource pool = admin;
            if (closed) {
                throw new IllegalStateException("the test databases are closed");
            }
            if (pool == null) {
                pool = Pools.open(settings, settings.baseDatabase(), settings.user(), settings.ownerPassword().orElse(null),
                        ADMIN_POOL_SIZE, DatabaseSettings.USER_PROPERTY);
                admin = pool;
                installHook();
                sweep(LEFTOVER_AGE);
            }
            return pool;
        }
    }

    /**
     * Drops what earlier runs left behind: the copies older than {@code age} that no session uses, and, when no other JVM holds their
     * lock, the templates of other schema files and an unfinished template build. Returns the dropped names.
     */
    public List<String> sweep(Duration age) {
        LocalDateTime limit = LocalDateTime.now(ZoneOffset.UTC).minus(age);
        String current = settings.baseDatabase() + "_tpl_" + schemaDigest();
        List<String> dropped = new ArrayList<>();
        try (Connection connection = admin().getConnection()) {
            Map<String, Boolean> databases = databasesInUse(connection);
            for (Map.Entry<String, Boolean> database : databases.entrySet()) {
                String name = database.getKey();
                boolean inUse = database.getValue();
                Matcher copy = clonePattern.matcher(name);
                if (copy.matches() && !inUse && !open.contains(name)
                        && LocalDateTime.parse(copy.group(1), STAMP).isBefore(limit)) {
                    dropDatabase(name);
                    dropped.add(name);
                } else if ((templatePattern.matcher(name).matches() && !name.equals(current) || isStaleVersionTemplate(name)
                        || buildPattern.matcher(name).matches()) && !inUse && dropUnderLock(connection, name)) {
                    dropped.add(name);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot sweep the databases of earlier test runs: " + Pools.reasonOf(e), e);
        }
        if (!dropped.isEmpty()) {
            LOG.warn("dropped {} test databases of earlier runs: {}", dropped.size(), dropped);
        }
        return dropped;
    }

    /** Whether {@code name} is a template of a version whose schema files are no longer those on the class path. */
    private boolean isStaleVersionTemplate(String name) {
        Matcher version = versionTemplatePattern.matcher(name);
        return version.matches() && !version.group(2).equals(schemaDigest(Integer.parseInt(version.group(1))));
    }

    /** The databases of the instance whose names the tests make, with whether a session is connected to each. */
    private Map<String, Boolean> databasesInUse(Connection connection) throws SQLException {
        Map<String, Boolean> found = new java.util.TreeMap<>();
        try (PreparedStatement query = connection.prepareStatement("SELECT d.datname, EXISTS (SELECT 1 FROM pg_stat_activity a "
                + "WHERE a.datname = d.datname) FROM pg_database d WHERE d.datname LIKE ?")) {
            query.setString(1, settings.baseDatabase().replace("_", "\\_") + "\\_%");
            try (ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    found.put(rows.getString(1), rows.getBoolean(2));
                }
            }
        }
        return found;
    }

    private boolean dropUnderLock(Connection connection, String name) throws SQLException {
        String templateName = name.replace("_tpb_", "_tpl_").replaceFirst("_tpw(\\d+)_", "_tpv$1_");
        long key = lockKey(templateName);
        if (!AdvisoryLock.isAcquiredAtOnce(connection, key)) {
            return false;
        }
        try (AdvisoryLock _ = new AdvisoryLock(connection, key)) {
            dropDatabase(name);
            return true;
        }
    }

    private static String requirePlainDatabaseName(String name) {
        if (!DatabaseSettings.PLAIN_NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("not a plain database name: " + name);
        }
        return name;
    }

    private static void setLocalConfig(Connection connection, String key, String value) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT set_config(?, ?, true)")) {
            statement.setString(1, key);
            statement.setString(2, value);
            statement.execute();
        }
    }

    /** Opens the owner pool on the base database (and verifies it with a constant probe query). */
    void openAdminPool() {
        try (Connection connection = admin().getConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT 1")) {
            statement.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("the test database refused the readiness probe: " + Pools.reasonOf(e), e);
        }
    }

    /** Isolated leftover databases used by sweep tests without exposing raw DDL helpers. */
    @RequiredArgsConstructor
    final class SweepFixture implements AutoCloseable {

        @Getter(AccessLevel.PACKAGE)
        private final TestDatabases isolated;
        private final String baseName;
        @Getter(AccessLevel.PACKAGE)
        private final String oldCopy;
        @Getter(AccessLevel.PACKAGE)
        private final String youngCopy;
        @Getter(AccessLevel.PACKAGE)
        private final String otherTemplate;
        @Getter(AccessLevel.PACKAGE)
        private final String currentTemplate;

        private final List<String> versionTemplates = new ArrayList<>();

        /** Creates an empty template of a version under the isolated prefix and returns its name. */
        String addVersionTemplate(int version, String digest) {
            String name = baseName + "_tpv" + version + "_" + digest;
            createDatabase(name);
            versionTemplates.add(name);
            return name;
        }

        /** Closes the pool of the isolated databases and drops every database of the fixture, also when one of them fails. */
        @Override
        public void close() {
            List<Runnable> steps = new ArrayList<>();
            steps.add(isolated::shutDown);
            for (String name : versionTemplates) {
                steps.add(() -> dropDatabase(name));
            }
            for (String name : List.of(oldCopy, youngCopy, otherTemplate, currentTemplate, baseName)) {
                steps.add(() -> dropDatabase(name));
            }
            Closing.runAll(steps);
        }
    }

    /** Creates an isolated sweep fixture prefix and leftover databases for {@link #sweep(Duration)} tests. */
    SweepFixture createSweepFixture(Duration oldAge) {
        String baseName = settings.baseDatabase() + "_swp_"
                + java.util.UUID.randomUUID().toString().substring(0, 8);
        DatabaseSettings isolatedSettings = new DatabaseSettings(settings.urlOf(baseName), settings.user(),
                settings.appUser(), settings.ownerPasswordFile(), settings.appPasswordFile());
        TestDatabases isolated = new TestDatabases(isolatedSettings);
        String stamp = LocalDateTime.now(ZoneOffset.UTC).minus(oldAge).format(STAMP);
        String youngStamp = LocalDateTime.now(ZoneOffset.UTC).format(STAMP);
        String oldCopy = baseName + "_c" + stamp + "_0badc0de";
        String youngCopy = baseName + "_c" + youngStamp + "_12345678";
        String otherTemplate = baseName + "_tpl_000000000000";
        String currentTemplate = baseName + "_tpl_" + schemaDigest();
        SweepFixture fixture = new SweepFixture(isolated, baseName, oldCopy, youngCopy, otherTemplate, currentTemplate);
        try {
            createDatabase(baseName);
            // Open the isolated admin pool before seeding leftovers so its first-use sweep does not drop them early.
            isolated.openAdminPool();
            createDatabase(oldCopy);
            createDatabase(youngCopy);
            createDatabase(otherTemplate);
            createDatabase(currentTemplate);
            return fixture;
        } catch (RuntimeException failure) {
            try {
                fixture.close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /** Creates a database whose name matches {@link DatabaseSettings#PLAIN_NAME}. */
    private void createDatabase(String name) {
        String database = requirePlainDatabaseName(name);
        try (Connection connection = admin().getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database);
        } catch (SQLException e) {
            throw new IllegalStateException("the test database refused to create database " + database + ": "
                    + Pools.reasonOf(e), e);
        }
    }

    private void createDatabaseFromTemplate(String name, String source) {
        String database = requirePlainDatabaseName(name);
        String template = requirePlainDatabaseName(source);
        // Compute before borrowing a connection so serverVersion() never borrows a second slot from ADMIN_POOL_SIZE (2).
        String strategy = copyStrategy();
        try (Connection connection = admin().getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database + " TEMPLATE " + template + strategy);
        } catch (SQLException e) {
            throw new IllegalStateException("the test database refused to create database " + database + " from template "
                    + template + ": " + Pools.reasonOf(e), e);
        }
    }

    private void createEmptyDatabase(String name) {
        String database = requirePlainDatabaseName(name);
        // Compute before borrowing a connection so serverVersion() never borrows a second slot from ADMIN_POOL_SIZE (2).
        String locale = localeOfBase();
        try (Connection connection = admin().getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + database + " TEMPLATE template0" + locale);
        } catch (SQLException e) {
            throw new IllegalStateException("the test database refused to create empty database " + database + ": "
                    + Pools.reasonOf(e), e);
        }
    }

    private void renameDatabase(String currentName, String newName) {
        String current = requirePlainDatabaseName(currentName);
        String target = requirePlainDatabaseName(newName);
        try (Connection connection = admin().getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("ALTER DATABASE " + current + " RENAME TO " + target);
        } catch (SQLException e) {
            throw new IllegalStateException("the test database refused to rename database " + current + " to " + target + ": "
                    + Pools.reasonOf(e), e);
        }
    }

    /** Drops a database if it exists, optionally forcing connected sessions closed. */
    private void dropDatabaseIfExists(String name, boolean force) {
        String database = requirePlainDatabaseName(name);
        String sql = force ? "DROP DATABASE IF EXISTS " + database + " WITH (FORCE)" : "DROP DATABASE IF EXISTS " + database;
        try (Connection connection = admin().getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("the test database refused to drop database " + database + ": "
                    + Pools.reasonOf(e), e);
        }
    }

    /** The names of the copies of this JVM that are not dropped yet. */
    public Set<String> openDatabases() {
        return Set.copyOf(open);
    }

    private void installHook() {
        if (hook == null) {
            hook = new Thread(this::shutDown, "ledger-test-databases-shutdown");
            Runtime.getRuntime().addShutdownHook(hook);
        }
    }

    /** Takes the hook off, which would otherwise keep closed databases until the JVM ends. */
    private void removeHook() {
        if (hook == null) {
            return;
        }
        try {
            Runtime.getRuntime().removeShutdownHook(hook);
        } catch (IllegalStateException ending) {
            LOG.debug("the JVM is ending, so the hook of the test databases stays", ending);
        }
        hook = null;
    }

    /**
     * Drops the copies that are still there, then closes the pool: one hook, so the order is fixed. Done once. The hook of Spring
     * closes the contexts at the same time, so a copy may still have sessions; nothing needs them any more, and a drop that does not
     * end them waits five seconds for each copy before it is refused.
     */
    void shutDown() {
        synchronized (lock) {
            if (closed) {
                return;
            }
            try (HikariDataSource _ = admin) {
                for (String name : List.copyOf(open)) {
                    try {
                        dropDatabaseIfExists(name, true);
                    } catch (RuntimeException e) {
                        LOG.warn("the test database {} could not be dropped at the end of the test JVM; a later run sweeps it", name, e);
                    }
                }
            } finally {
                closed = true;
                removeHook();
            }
        }
    }
}
