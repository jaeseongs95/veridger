// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Connection;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.veridger.database.driver.DatabaseProductName;
import org.veridger.database.driver.RegisteredDriver;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.springframework.boot.jdbc.DatabaseDriver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;

/**
 * Builds the SQL that the repositories do not write as one fixed text: the row limit, the long text column type, the probe that
 * proves the encoding of the database, the write lock of a table and the insert of a row whose key another row may hold. PostgreSQL
 * 18 or later is the one database the ledger supports and tests (docs/compatibility.md), so every text here is PostgreSQL's, and the
 * builder refuses a database that is not PostgreSQL ({@code DATABASE_PRODUCT_UNSUPPORTED}) before it gives the first text. The
 * schema migrator asks for the same check ({@link #requirePostgreSql()}) before it applies a file, so a migration never starts on
 * another product. Every value stays a bind parameter; the builder only joins fixed fragments and the names of tables and columns
 * that the code of the repositories gives (checked as lowercase identifiers).
 *
 * <p>Ported from the AGS SqlBuilder (AGS repository jaeseongs95/sennard-source, commit 1ad1b8e7; AGS is AGPL-3.0-or-later,
 * like the ledger 2.0). Changes for the ledger: its own business failures ({@link InfrastructureException}) instead of the
 * AGS store exceptions; the product name is read through {@link DatabaseProductName}, the one class that catches the JDBC
 * exception (the database module catches {@code SQLException} only in the driver package); one product instead of a dialect per
 * product.
 *
 * <p>No transaction is opened here (principle 4.4): the connection is taken with {@link DataSourceUtils}, so a caller inside
 * a transaction reuses the connection of that transaction, and is released the same way.
 */
@Component
public class SqlBuilder {

    /** The oldest major version of PostgreSQL that the ledger runs on (docs/compatibility.md): the one place that names it. */
    private static final int MINIMUM_MAJOR_VERSION = 18;

    private final DataSource dataSource;
    private volatile boolean confirmed;

    /** @param dataSource the one DataSource of the application (principle 3.9) */
    public SqlBuilder(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Refuses, on the first ask, a database whose connection does not report PostgreSQL; a refusal is not remembered, so every
     * later ask reads the product again.
     *
     * @throws InfrastructureException DATABASE_PRODUCT_UNSUPPORTED
     */
    public void requirePostgreSql() {
        if (confirmed) {
            return;
        }
        // Take the connection before the lock: another thread may hold the only connection of the pool in a transaction,
        // and a thread that waited for a connection inside the lock would block it for good.
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            synchronized (this) {
                if (!confirmed) {
                    requirePostgreSqlProduct(DatabaseProductName.of(connection));
                    confirmed = true;
                }
            }
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    /** What {@link #generateLimit} joins into the clause: a named or positional parameter, or a fixed positive number of rows. */
    private static final Pattern LIMIT_PARAMETER = Pattern.compile("\\?|:[a-z][a-z0-9_]*|[1-9]\\d{0,8}");

    /**
     * The row-limit clause; the parameter is a JDBC placeholder ({@code :name} or {@code ?}) or a number the code writes.
     *
     * @throws IllegalArgumentException a parameter of any other form
     */
    public String generateLimit(String parameter) {
        if (!LIMIT_PARAMETER.matcher(parameter).matches()) {
            throw new IllegalArgumentException("the row limit is a parameter marker or a positive number: " + parameter);
        }
        requirePostgreSql();
        // https://www.postgresql.org/docs/current/sql-select.html#SQL-LIMIT
        return "FETCH FIRST " + parameter + " ROWS ONLY";
    }

    /** What the schema files write where a long text column type belongs; {@link #LONG_TEXT_TYPE} is put in its place. */
    public static final String LONG_TEXT_PLACEHOLDER = "${long_text}";

    /**
     * The type for columns that hold far more than the longest text of the ledger (a field holds at most 20000 characters, only
     * {@code origin_ref}, the other fields 4000 or fewer, see {@code TextRule}, and the history keeps a JSON of the record).
     * TEXT stores strings of any length, about 1 GB at most
     * (<a href="https://www.postgresql.org/docs/current/datatype-character.html">character types</a>).
     */
    public static final String LONG_TEXT_TYPE = "TEXT";

    /**
     * The text that the encoding probe sends: two Korean letters (U+D55C, U+AE00) and one emoji outside the Basic Multilingual Plane
     * (U+1F600); the build compiles the sources in UTF-8 ({@code DatabaseEncodingTest} asserts the code points of the constant:
     * three code points, ten bytes in UTF-8, four UTF-16 code units). A database that does not store UTF-8 cannot give it back (it
     * answers a replacement character or a question mark, or a length counted in bytes, or fails with a data exception).
     */
    public static final String ENCODING_PROBE_TEXT = "한글😀";

    /** The number of code points of {@link #ENCODING_PROBE_TEXT}, which the probe query has to answer. */
    public static final int ENCODING_PROBE_CODE_POINTS = 3;

    /**
     * The probe that proves that the database stores UTF-8 (JDBC has no call for the encoding). The caller binds
     * {@link #ENCODING_PROBE_TEXT} to both placeholders; the query gives back the length and the value, and the database judges
     * nothing: the caller refuses an answer whose length is not {@link #ENCODING_PROBE_CODE_POINTS} or whose value is not the text
     * sent. The query casts the bind value to a character type, so the value passes through the database and not only through the
     * driver; the character set is one property of a PostgreSQL database, which the probe proves.
     */
    public String generateEncodingProbe() {
        requirePostgreSql();
        // CHAR_LENGTH counts characters, code points in a UTF-8 database: https://www.postgresql.org/docs/current/functions-string.html
        return "SELECT CHAR_LENGTH(CAST(? AS VARCHAR(40))), CAST(? AS VARCHAR(40))";
    }

    /** Tables locked before a schema file that checks or moves their rows. */
    enum LockTable {
        TEST_CASE("test_case", "LOCK TABLE test_case IN EXCLUSIVE MODE"),
        TEST_CASE_ALIAS("test_case_alias", "LOCK TABLE test_case_alias IN EXCLUSIVE MODE"),
        TEST_SELECTOR("test_selector", "LOCK TABLE test_selector IN EXCLUSIVE MODE"),
        TEST_SCOPE_MEMBER("test_scope_member", "LOCK TABLE test_scope_member IN EXCLUSIVE MODE"),
        MILESTONE("milestone", "LOCK TABLE milestone IN EXCLUSIVE MODE"),
        MILESTONE_CRITERION("milestone_criterion", "LOCK TABLE milestone_criterion IN EXCLUSIVE MODE"),
        MILESTONE_ITEM("milestone_item", "LOCK TABLE milestone_item IN EXCLUSIVE MODE"),
        TEST_CASE_MILESTONE("test_case_milestone", "LOCK TABLE test_case_milestone IN EXCLUSIVE MODE"),
        HISTORY("history", "LOCK TABLE history IN EXCLUSIVE MODE");

        private final String tableName;
        private final String lockSql;

        LockTable(String tableName, String lockSql) {
            this.tableName = tableName;
            this.lockSql = lockSql;
        }

        String tableName() {
            return tableName;
        }
    }

    /**
     * Locks a table of the closed set against every write of another transaction until the transaction of the caller ends, while
     * reads go on. The migrator takes it on the tables whose rows a schema file moves before it checks them, so that no row can be
     * written between the check and the file.
     */
    void lockTable(JdbcClient jdbc, LockTable table) {
        requirePostgreSql();
        // EXCLUSIVE conflicts with ROW EXCLUSIVE (INSERT, UPDATE, DELETE) and allows ACCESS SHARE (SELECT), held to the end of the
        //   transaction: https://www.postgresql.org/docs/current/sql-lock.html
        //   https://www.postgresql.org/docs/current/explicit-locking.html#LOCKING-TABLES
        jdbc.sql(table.lockSql).update();
    }

    /**
     * The name of a table or a column that a statement of the builder may join into its text: a lowercase SQL identifier as the
     * schema files write it. The names come from the code of the repositories, never from a value from outside; the check keeps
     * anything else (a quote, a space, a parameter marker) out of the statement.
     */
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z][a-z0-9_]*");

    /**
     * An INSERT of one row that is skipped when another row already holds its key. Every column is bound as the named parameter of
     * its own name ({@code :column}); the statement holds no value. A row of the same key that a transaction still in flight
     * inserted is waited for: the row is inserted when that transaction rolls back and skipped when it commits. Another unique key
     * that is taken still fails the statement.
     *
     * @param sql the statement
     */
    public record InsertUnlessKey(String sql) {

        /**
         * Runs the statement on {@code jdbc} and tells whether the row was inserted. The statement text is this record's own (made
         * of checked identifiers); the caller only binds the values.
         *
         * @param jdbc the client the statement runs on
         * @param bind binds every column (the named parameter of its own name) to the statement it is given
         * @return true when the row was inserted, false when another row holds the key (committed before, or by a transaction
         *         that this one waited for); the transaction stays usable either way
         */
        public boolean insert(JdbcClient jdbc, UnaryOperator<JdbcClient.StatementSpec> bind) {
            return bind.apply(jdbc.sql(sql)).update() == 1;
        }
    }

    /**
     * The insert into {@code table} of {@code columns} that is skipped when another row holds the same values of {@code key} (a
     * part of the columns that is a unique key of the table); see {@link InsertUnlessKey}.
     *
     * @throws IllegalArgumentException a name that is not a lowercase identifier, no column, a column twice, or a key that is
     *         empty or not a part of the columns
     */
    public InsertUnlessKey generateInsertUnlessKey(String table, List<String> columns, List<String> key) {
        checkKeyedWrite(table, columns, key);
        requirePostgreSql();
        // A failed statement aborts the transaction, every later command is refused until the rollback, so the duplicate key
        //   must not fail: https://www.postgresql.org/docs/current/tutorial-transactions.html
        //   ON CONFLICT (key) DO NOTHING; the conflict target names the unique key, so a conflict on any other unique key still
        //   fails: https://www.postgresql.org/docs/current/sql-insert.html#SQL-ON-CONFLICT
        //   The unique check waits for a conflicting insert of a transaction in flight ("the would-be inserter must wait to see
        //   if that transaction commits"): https://www.postgresql.org/docs/current/index-unique-checks.html; with ON CONFLICT
        //   the commit of that transaction makes the statement do nothing instead of failing (run by SqlBuilderKeyedWriteTest)
        return new InsertUnlessKey(insert(table, columns) + " ON CONFLICT (" + String.join(", ", key) + ") DO NOTHING");
    }

    /**
     * The statement that inserts into {@code table} the row of {@code columns}. When another row holds the same values of
     * {@code key} (a part of the columns that is a unique key of the table), it sets the columns {@code updated} of that row to
     * the values given instead. Every column is bound as the named parameter of its own name ({@code :column}); the statement holds no
     * value, so it can be run as a JDBC batch. It inserts or updates even when another transaction inserts the same key at the
     * same time.
     *
     * @throws IllegalArgumentException a name that is not a lowercase identifier, no column, a column twice, a key that is empty
     *         or not a part of the columns, or updated columns that are empty, not a part of the columns or a part of the key
     */
    public String generateUpsert(String table, List<String> columns, List<String> key, List<String> updated) {
        checkKeyedWrite(table, columns, key);
        checkNames("updated", updated);
        if (updated.isEmpty() || !Set.copyOf(columns).containsAll(updated) || updated.stream().anyMatch(key::contains)) {
            throw new IllegalArgumentException("the updated columns must be columns outside the key: " + updated);
        }
        requirePostgreSql();
        // "ON CONFLICT DO UPDATE guarantees an atomic INSERT or UPDATE outcome; provided there is no independent error, one of
        //   those two outcomes is guaranteed, even under high concurrency"; DO UPDATE needs the conflict target; EXCLUDED is the
        //   row proposed for insertion: https://www.postgresql.org/docs/current/sql-insert.html#SQL-ON-CONFLICT
        return insert(table, columns) + " ON CONFLICT (" + String.join(", ", key) + ") DO UPDATE SET "
                + String.join(", ", updated.stream().map(column -> column + " = EXCLUDED." + column).toList());
    }

    /**
     * Same as {@link #generateUpsert(String, List, List, List)}, except {@code bumpedColumn} is incremented atomically
     * ({@code table.col + 1}) on conflict instead of taking {@code EXCLUDED.col}.
     *
     * @throws IllegalArgumentException a name that is not a lowercase identifier, invalid {@code columns}/{@code key}/
     *         {@code updated}, or a {@code bumpedColumn} not in non-key columns outside {@code updated}
     */
    public String generateUpsert(String table, List<String> columns, List<String> key, List<String> updated,
            String bumpedColumn) {
        checkKeyedWrite(table, columns, key);
        checkNames("updated", updated);
        checkNames("bumpedColumn", List.of(bumpedColumn));
        Set<String> allColumns = Set.copyOf(columns);
        if (updated.isEmpty() || !allColumns.containsAll(updated) || updated.stream().anyMatch(key::contains)) {
            throw new IllegalArgumentException("the updated columns must be columns outside the key: " + updated);
        }
        if (!allColumns.contains(bumpedColumn) || key.contains(bumpedColumn) || updated.contains(bumpedColumn)) {
            throw new IllegalArgumentException(
                    "the bumped column must be a non-key column outside updated: " + bumpedColumn);
        }
        requirePostgreSql();
        String assignments = Stream.concat(
                updated.stream().map(column -> column + " = EXCLUDED." + column),
                Stream.of(bumpedColumn + " = " + table + "." + bumpedColumn + " + 1"))
                .collect(Collectors.joining(", "));
        return insert(table, columns) + " ON CONFLICT (" + String.join(", ", key) + ") DO UPDATE SET " + assignments;
    }

    private static String insert(String table, List<String> columns) {
        return "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES ("
                + String.join(", ", columns.stream().map(column -> ":" + column).toList()) + ")";
    }

    private static void checkKeyedWrite(String table, List<String> columns, List<String> key) {
        checkNames("table", List.of(table));
        checkNames("columns", columns);
        checkNames("key", key);
        if (columns.isEmpty() || key.isEmpty() || !Set.copyOf(columns).containsAll(key)) {
            throw new IllegalArgumentException("the key must be a non-empty part of the non-empty columns: " + key + " of "
                    + columns);
        }
    }

    private static void checkNames(String what, List<String> names) {
        if (names.stream().distinct().count() != names.size()) {
            throw new IllegalArgumentException(what + " names a column twice: " + names);
        }
        for (String name : names) {
            if (!IDENTIFIER.matcher(name).matches()) {
                throw new IllegalArgumentException(what + " holds a name that is not a lowercase identifier: " + name);
            }
        }
    }

    private static final Pattern ORDER_BY_CLAUSE = Pattern.compile("(?is)\\bORDER\\s+BY\\b");

    /**
     * Appends the row limit to an otherwise complete query; the query itself must have an ORDER BY, so the rows it keeps are always
     * the same (one inside parentheses, of a subquery or a window, or inside a text literal does not order the rows of the query).
     */
    public String applyLimit(String statement, String parameter) {
        if (!ORDER_BY_CLAUSE.matcher(outermost(statement)).find()) {
            throw new IllegalArgumentException("applyLimit requires an ORDER BY clause, so the rows it keeps are always the same");
        }
        return statement + " " + generateLimit(parameter);
    }

    /** The text of {@code statement} outside every parenthesis and text literal. */
    private static String outermost(String statement) {
        StringBuilder text = new StringBuilder(statement.length());
        int depth = 0;
        boolean literal = false;
        for (char c : statement.toCharArray()) {
            if (c == '\'') {
                literal = !literal;
            } else if (!literal) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    text.append(' ');
                } else if (depth == 0) {
                    text.append(c);
                }
            }
        }
        return text.toString();
    }

    /** Wraps a fixed lateral subquery carrying an {@code ORDER BY} clause with the row limit and enclosing fixed SQL. */
    public String wrapLateralLimit(String prefix, String inner, String parameter, String suffix) {
        return prefix + applyLimit(inner, parameter) + suffix;
    }

    /**
     * Refuses a JDBC URL that does not name PostgreSQL (no connection is made); the refusal names the URL without its password.
     *
     * @throws InfrastructureException DATABASE_PRODUCT_UNSUPPORTED
     */
    public static void requirePostgreSqlUrl(String jdbcUrl) {
        if (DatabaseDriver.fromJdbcUrl(jdbcUrl) != DatabaseDriver.POSTGRESQL) {
            throw new InfrastructureException(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED,
                    List.of(RegisteredDriver.sanitize(jdbcUrl)));
        }
    }

    /**
     * Refuses a product name ({@code DatabaseMetaData.getDatabaseProductName()}) that is not PostgreSQL's.
     *
     * @throws InfrastructureException DATABASE_PRODUCT_UNSUPPORTED
     */
    public static void requirePostgreSqlProduct(@Nullable String productName) {
        if (DatabaseDriver.fromProductName(productName) != DatabaseDriver.POSTGRESQL) {
            throw new InfrastructureException(InfrastructureCode.DATABASE_PRODUCT_UNSUPPORTED,
                    List.of(String.valueOf(productName)));
        }
    }

    /**
     * Checks the configured URL and the product the connection reports, before the pool is made ready: the URL must name
     * PostgreSQL, and a connection of a URL that names PostgreSQL must report it (a driver or a proxy that connects elsewhere).
     *
     * @throws InfrastructureException DATABASE_PRODUCT_UNSUPPORTED for a URL that does not name PostgreSQL,
     *         DATABASE_PRODUCT_MISMATCH (the configured product and the name the connection reports) when the connection is of
     *         another product
     */
    public static void requireSame(String jdbcUrl, @Nullable String productName) {
        requirePostgreSqlUrl(jdbcUrl);
        if (DatabaseDriver.fromProductName(productName) != DatabaseDriver.POSTGRESQL) {
            throw new InfrastructureException(InfrastructureCode.DATABASE_PRODUCT_MISMATCH,
                    List.of(DatabaseDriver.POSTGRESQL.name(), String.valueOf(productName)));
        }
    }

    /**
     * Refuses a PostgreSQL server that is older than {@link #MINIMUM_MAJOR_VERSION}.
     *
     * @param major   the major version that the connection reports
     * @param version the whole version as the server writes it, for the refusal
     * @throws InfrastructureException DATABASE_VERSION_TOO_OLD
     */
    public static void requireSupportedVersion(int major, String version) {
        if (major < MINIMUM_MAJOR_VERSION) {
            throw new InfrastructureException(InfrastructureCode.DATABASE_VERSION_TOO_OLD,
                    List.of(version, Integer.toString(MINIMUM_MAJOR_VERSION)));
        }
    }
}
