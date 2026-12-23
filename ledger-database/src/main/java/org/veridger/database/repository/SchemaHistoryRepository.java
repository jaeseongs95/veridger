// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.DatabaseMetaDataCallback;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.jdbc.support.MetaDataAccessException;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.value.Sha256;

/**
 * The migration bookkeeping on the ledger {@link DataSource}: the table {@code schema_history}, the history of the three products
 * in one form (one row per attempt, key {@code (version, attempt)}; a row is inserted as FAILED when its attempt starts and the
 * attempt turns that one row to SUCCEEDED at its end; no other row is updated, none is deleted) and its rows. A repository like
 * the others: it takes the {@link JdbcClient} and the data source of the
 * container (principle 3.9), and joins the transaction of its caller (principle 4.4; the migrator's service method). The
 * schema of the tables ({@code ledger.schema.name}) is a property of that one data source: its connections are made with
 * that schema ({@code DriverDataSources}), so nothing here chooses a schema per call.
 *
 * <p>The one exception to "one data source" is the check of the application account ({@code ApplicationAccountAccess}),
 * which asks the same questions over a connection of the application account; its configuration makes a second instance
 * over that account's data source.
 */
@Repository
public class SchemaHistoryRepository {

    /** Result of one attempt to apply a version; a row starts as FAILED (the claim of the attempt) and turns to SUCCEEDED at its end. */
    public enum Outcome {
        SUCCEEDED, FAILED
    }

    /**
     * One row of schema_history: attempt number {@code attempt} (from 1) of {@code version}, with the file name and the SHA-256 of
     * the file before the placeholder is replaced.
     */
    public record Row(int version, int attempt, String script, Sha256 digest, Instant appliedAt, Outcome outcome) {
    }

    /** The smallest project key, or {@code NULL} without a project: ANSI SQL, one row, no row limit clause needed. */
    private static final String FIRST_PROJECT = "SELECT MIN(id) FROM project";
    private static final Pattern SIMPLE_NAME = Pattern.compile("[a-z][a-z0-9_]{0,29}");
    /** The name of the history table. */
    public static final String HISTORY_TABLE = "schema_history";

    private final DataSource dataSource;
    private final JdbcClient jdbc;

    public SchemaHistoryRepository(JdbcClient jdbc, DataSource dataSource) {
        this.jdbc = jdbc;
        this.dataSource = dataSource;
    }

    /** The name as the database stores an unquoted identifier (JDBC metadata tells the folding). */
    public static String fold(DatabaseMetaData metaData, String name) throws SQLException {
        if (metaData.storesUpperCaseIdentifiers()) {
            return name.toUpperCase(Locale.ROOT);
        }
        return metaData.storesLowerCaseIdentifiers() ? name.toLowerCase(Locale.ROOT) : name;
    }

    /**
     * A name as the exact pattern of {@code DatabaseMetaData.getTables} and the other catalog calls: their schema and table
     * arguments are LIKE patterns (JDBC), where {@code _} and {@code %} are wildcards, so {@code schema_history} would match
     * {@code schemaXhistory} too. The escape character is the one the driver reports
     * ({@code getSearchStringEscape}); a driver that reports none gets the name unchanged. A null stays null (no restriction).
     */
    public static @Nullable String exactPattern(DatabaseMetaData metaData, @Nullable String name) throws SQLException {
        String escape = metaData.getSearchStringEscape();
        if (name == null || escape == null || escape.isEmpty()) {
            return name;
        }
        StringBuilder exact = new StringBuilder(name.length() + 4);
        for (char c : name.toCharArray()) {
            if (c == '_' || c == '%' || escape.indexOf(c) >= 0) {
                exact.append(escape);
            }
            exact.append(c);
        }
        return exact.toString();
    }

    /**
     * Reads the database metadata through Spring's {@link JdbcUtils}, which gets and releases the connection. This and
     * {@link #fold} are the contact points with raw JDBC metadata, kept to the few questions that no Spring Data or
     * {@code JdbcClient} call answers: whether a table or a schema exists, how the database folds an unquoted identifier,
     * and the nullability and length of a column (the schema files and the database stay the one source of truth).
     */
    public static <T> T inspect(DataSource dataSource, DatabaseMetaDataCallback<T> callback) {
        try {
            return JdbcUtils.extractDatabaseMetaData(dataSource, callback);
        } catch (MetaDataAccessException e) {
            throw new InfrastructureException(InfrastructureCode.INTERNAL_ERROR,
                    List.of("cannot inspect the database"), e);
        }
    }

    /** Whether the schema is there (the JDBC metadata folds the name like the database does). */
    public boolean schemaExists(String schema) {
        if (!SIMPLE_NAME.matcher(schema).matches()) {
            throw new IllegalArgumentException("schema name must be lower case letters, digits and _ (max 30): "
                    + schema);
        }
        return inspect(dataSource, metaData -> {
            String folded = fold(metaData, schema);
            try (ResultSet rs = metaData.getSchemas()) {
                while (rs.next()) {
                    if (folded.equalsIgnoreCase(rs.getString("TABLE_SCHEM"))) {
                        return true;
                    }
                }
            }
            return false;
        });
    }

    /**
     * Reads no row of {@code table} (a table of the grant template), to prove that the account of this connection may read it.
     * A table that an upgrade made again loses the grants of the old one, so this fails until they are given again. The
     * statement is the fixed one kept for the table ({@link TableReadProbes}); a table without one is refused before any
     * statement.
     *
     * @throws IllegalArgumentException when no statement is kept for the table
     * @throws org.springframework.dao.DataAccessException when the database refuses the read
     */
    public void probeRead(String table) {
        TableReadProbes.execute(jdbc, table);
    }

    /**
     * Reads no row of any of {@code tables}, as {@link #probeRead} does for one, in a single statement. A refusal does not say
     * for which table it is.
     *
     * @param tables at least one table
     * @throws IllegalArgumentException when no statement is kept for one of the tables
     * @throws org.springframework.dao.DataAccessException when the database refuses the read of a table
     */
    public void probeReads(List<String> tables) {
        TableReadProbes.executeTogether(jdbc, tables);
    }

    /**
     * Who the connections are and where they are: the account the database reports and the schema the connection is in
     * ({@code Connection.getSchema}), or {@code null} when the connection is in no schema. A connection is in the schema that
     * was chosen for it only when its account may use that schema; on PostgreSQL a schema in the search path that the account
     * may not use is skipped, so the connection then reports no schema (or another one).
     *
     * @param account the account name, as the database reports it
     * @param schema  the schema of the connection, or {@code null}
     */
    public record Session(String account, @Nullable String schema) {
    }

    /** The account and the schema of a connection of this data source. */
    public Session session() {
        return inspect(dataSource, metaData -> new Session(metaData.getUserName(), metaData.getConnection().getSchema()));
    }

    /** The names of the tables in the schema of the connection, lower case. */
    public Set<String> tableNames() {
        return inspect(dataSource, metaData -> {
            Connection connection = metaData.getConnection();
            Set<String> names = new HashSet<>();
            try (ResultSet rs = metaData.getTables(connection.getCatalog(),
                    exactPattern(metaData, connection.getSchema()), "%", new String[] {"TABLE"})) {
                while (rs.next()) {
                    names.add(rs.getString("TABLE_NAME").toLowerCase(Locale.ROOT));
                }
            }
            return Set.copyOf(names);
        });
    }

    /**
     * Whether the ledger holds data: a project, as every record belongs to one. One fixed statement on every product: the
     * smallest key of the primary key ({@link #FIRST_PROJECT}) is one row, read from the end of the key index, so a large
     * ledger is not scanned, and it is {@code NULL} when there is no project.
     *
     * @throws org.springframework.dao.DataAccessException when the database refuses the read
     */
    public boolean holdsProject() {
        return jdbc.sql(FIRST_PROJECT).query((rs, _) -> rs.getString(1)).list().stream().anyMatch(Objects::nonNull);
    }

    /**
     * The test cases of a database at V56 that the {@code migrate} of the last release of the previous major version did not give
     * their number yet. V56 keeps the id of an earlier release both as {@code id} and as {@code prior_id}, and the same
     * {@code migrate} then gives each such case its number as {@code id}, one project after the other; no other statement writes
     * {@code prior_id}. So a case with both the same is one of an upgrade that stopped part way, whatever its texts are.
     */
    public long unnumberedTestCases() {
        return jdbc.sql("SELECT COUNT(*) FROM test_case WHERE prior_id = id").query(Long.class).single();
    }

    /**
     * Whether the schema of the connection holds the history table. The database itself is asked for the schema: a pooled
     * connection goes on answering {@code getSchema} with what it was before the transaction made the schema. A connection
     * without a schema has no history table, whatever other schemas hold.
     */
    public boolean tableExists() {
        return jdbc.sql("SELECT COUNT(*) FROM pg_tables WHERE schemaname = current_schema() AND tablename = 'schema_history'")
                .query(Long.class).single() > 0;
    }

    /**
     * Creates the history table: the columns and the key (version, attempt). The values of {@code outcome} are those of
     * {@link Outcome}, the one type that is written.
     */
    public void createTable() {
        jdbc.sql("CREATE TABLE schema_history ("
                + "version BIGINT NOT NULL, "
                + "attempt INTEGER NOT NULL, "
                + "script VARCHAR(255) NOT NULL, "
                + "digest CHAR(64) NOT NULL, "
                + "applied_at TIMESTAMP NOT NULL, "
                + "outcome VARCHAR(10) NOT NULL, "
                + "CONSTRAINT pk_schema_history PRIMARY KEY (version, attempt))").update();
    }

    /** Whether the table still has the check of {@code outcome} that the releases before 18 created it with. */
    public boolean hasOutcomeCheck() {
        return jdbc.sql("SELECT COUNT(*) FROM information_schema.table_constraints WHERE table_schema = current_schema() "
                + "AND table_name = 'schema_history' AND constraint_name = 'ck_schema_history_outcome'")
                .query(Long.class).single() > 0;
    }

    /**
     * Drops the check of {@code outcome}, as a statement of its own and never inside an attempt: an attempt has inserted its row,
     * and two attempts that both hold a row lock of this table and then alter it wait for each other.
     *
     * @throws org.springframework.dao.DataAccessException also when another runner has dropped it in the meantime
     */
    public void dropOutcomeCheck() {
        jdbc.sql("ALTER TABLE schema_history DROP CONSTRAINT ck_schema_history_outcome").update();
    }

    /**
     * The columns ({@code table.column}) of the tables of the schema of the connection whose collation is nondeterministic, which
     * may find two texts equal that differ in case or accents; in order. None when the schema does not exist yet.
     * <a href="https://www.postgresql.org/docs/current/collation.html#COLLATION-NONDETERMINISTIC">https://www.postgresql.org/docs/current/collation.html#COLLATION-NONDETERMINISTIC</a>
     */
    public List<String> nondeterministicColumns() {
        return jdbc.sql("""
                SELECT c.relname || '.' || a.attname FROM pg_attribute a
                JOIN pg_class c ON c.oid = a.attrelid
                JOIN pg_collation co ON co.oid = a.attcollation
                WHERE c.relnamespace = (SELECT n.oid FROM pg_namespace n WHERE n.nspname = current_schema())
                  AND c.relkind IN ('r', 'p') AND a.attnum > 0 AND NOT a.attisdropped AND NOT co.collisdeterministic
                ORDER BY 1
                """).query((rs, _) -> rs.getString(1)).list();
    }

    /**
     * Whether the default collation of the database (the one of a text that names none, which a new column gets) finds a name
     * equal to the same name in upper case or with an accent. It reads no table of the ledger (only the row of the database in
     * the catalog), so it is asked before the first file.
     */
    public boolean defaultCollationIsInexact() {
        return jdbc.sql("SELECT COUNT(*) FROM pg_database WHERE datname = current_database() "
                + "AND (:name = :upperCase OR :name = :accented)")
                .param("name", "ledger").param("upperCase", "LEDGER").param("accented", "lédger")
                .query(Long.class).single() > 0;
    }

    /** All attempts, by version and attempt. */
    public List<Row> rows() {
        List<Row> rows = new ArrayList<>(jdbc.sql(
                "SELECT version, attempt, script, digest, applied_at, outcome FROM schema_history ORDER BY version, attempt")
                .query((rs, _) -> new Row(rs.getInt("version"), rs.getInt("attempt"), rs.getString("script"),
                        new Sha256(rs.getString("digest")), Objects.requireNonNull(UtcTime.read(rs, "applied_at")),
                        Outcome.valueOf(rs.getString("outcome"))))
                .list());
        return List.copyOf(rows);
    }

    /**
     * Inserts a row: the claim of an attempt (outcome FAILED, the first statement of the transaction of the attempt, which holds the
     * key of the attempt in the database against a second runner) or the record of an attempt that failed (the same row, written in
     * a transaction of its own after the attempt was rolled back). A second row with the same version and attempt is the duplicate
     * key, which the migrator reads as "another runner has this attempt".
     */
    public void append(Row row) {
        jdbc.sql("INSERT INTO schema_history (version, attempt, script, digest, applied_at, outcome) "
                + "VALUES (:version, :attempt, :script, :digest, :at, :outcome)")
                .param("version", row.version())
                .param("attempt", row.attempt())
                .param("script", row.script())
                .param("digest", row.digest().hex())
                .param("at", UtcTime.toDb(row.appliedAt()))
                .param("outcome", row.outcome().name())
                .update();
    }

    /**
     * The last statement of an attempt: turns the row that this attempt inserted to SUCCEEDED. It changes that one row (the key and
     * the outcome FAILED that it was inserted with) and no other.
     *
     * @throws org.springframework.dao.IncorrectResultSizeDataAccessException when that row is not there (the attempt failed)
     */
    public void succeed(int version, int attempt) {
        int changed = jdbc.sql("UPDATE schema_history SET outcome = :succeeded WHERE version = :version AND attempt = :attempt "
                + "AND outcome = :failed").param("succeeded", Outcome.SUCCEEDED.name()).param("failed", Outcome.FAILED.name())
                .param("version", version).param("attempt", attempt).update();
        if (changed != 1) {
            throw new IncorrectResultSizeDataAccessException(1, changed);
        }
    }
}
