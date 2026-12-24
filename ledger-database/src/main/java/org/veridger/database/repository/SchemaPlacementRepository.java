// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.Collection;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Where the tables of the ledger sit in the database: the schema of the ledger, made the default schema of the database, and the
 * tables of an earlier installation moved there from {@code public}. Every statement is constant text: a name that is an
 * identifier (the schema, a table, the application account) is never joined into the SQL in Java. It is handed to the database
 * as a bind value of {@code set_config} under a name of the transaction ({@code ledger.*}, the form PostgreSQL gives to the
 * settings of an extension, <a href="https://www.postgresql.org/docs/current/runtime-config-custom.html">https://www.postgresql.org/docs/current/runtime-config-custom.html</a>), and the database quotes it
 * as an identifier ({@code format('%I')}, <a href="https://www.postgresql.org/docs/current/functions-string.html#FUNCTIONS-STRING-FORMAT">https://www.postgresql.org/docs/current/functions-string.html#FUNCTIONS-STRING-FORMAT</a>).
 * The settings are local to the transaction ({@code is_local}), so the methods that read them run in the one transaction of
 * their caller ({@code SchemaPlacement}).
 */
@Repository
public class SchemaPlacementRepository {

    private final JdbcClient jdbc;

    public SchemaPlacementRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Whether the account of the connection has the rights of the owner of the database, which {@code ALTER DATABASE} asks for: it
     * is the owner, it inherits the rights of the role that owns the database, or it is a superuser. {@code USAGE} asks for the
     * rights the account has without {@code SET ROLE}; {@code MEMBER} would also answer yes for a membership granted
     * {@code WITH INHERIT FALSE}, for which the database refuses the statement
     * (<a href="https://www.postgresql.org/docs/current/functions-info.html#FUNCTIONS-INFO-ACCESS">https://www.postgresql.org/docs/current/functions-info.html#FUNCTIONS-INFO-ACCESS</a>).
     */
    public boolean ownsDatabase() {
        return jdbc.sql("""
                SELECT pg_has_role(d.datdba, 'USAGE') FROM pg_database d WHERE d.datname = current_database()
                """).query(Boolean.class).single();
    }

    /** The account of the connection and the database, as the database names them. */
    public Names names() {
        return jdbc.sql("SELECT current_user, current_database()").query((rs, _) -> new Names(rs.getString(1), rs.getString(2)))
                .single();
    }

    /** The account of the connection and the database it is connected to. */
    public record Names(String account, String database) {
    }

    /** Names the schema of the ledger for the statements that follow in this transaction. */
    public void name(String schema) {
        jdbc.sql("SELECT set_config('ledger.schema', :schema, true)").param("schema", schema).query(String.class).single();
    }

    /**
     * Serializes schema placement on this database until the transaction ends, so concurrent {@code migrate} runs neither race
     * on {@code CREATE SCHEMA IF NOT EXISTS} nor collide while updating the database default {@code search_path}.
     */
    public void lock() {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('ledger.schema.placement', 0))").query(Object.class).optional();
    }

    /** Makes the named schema when it is missing. */
    public void createNamedSchema() {
        jdbc.sql("""
                DO $$
                BEGIN
                  EXECUTE format('CREATE SCHEMA IF NOT EXISTS %I', current_setting('ledger.schema'));
                END
                $$
                """).update();
    }

    /** Whether the named schema holds the history table of the ledger. */
    public boolean namedSchemaHasHistory() {
        return jdbc.sql("""
                SELECT COUNT(*) FROM pg_tables
                WHERE schemaname = current_setting('ledger.schema') AND tablename = 'schema_history'
                """).query(Long.class).single() > 0;
    }

    /** Whether the schema {@code public} holds the history table of the ledger (an installation of an earlier release). */
    public boolean publicHasHistory() {
        return jdbc.sql("""
                SELECT COUNT(*) FROM pg_tables WHERE schemaname = 'public' AND tablename = 'schema_history'
                """).query(Long.class).single() > 0;
    }

    /**
     * Moves the given tables that {@code public} holds to the named schema, with what belongs to them (their indexes,
     * constraints, the sequences of their identity columns and their grants: {@code ALTER TABLE ... SET SCHEMA},
     * <a href="https://www.postgresql.org/docs/current/sql-altertable.html">https://www.postgresql.org/docs/current/sql-altertable.html</a>). A name that {@code public} does not hold is skipped.
     *
     * @param tables the names of the tables of the ledger, plain identifiers
     * @return how many tables were moved
     */
    public int movePublicTables(Collection<String> tables) {
        jdbc.sql("SELECT set_config('ledger.tables', :tables, true)").param("tables", String.join(",", tables))
                .query(String.class).single();
        long present = jdbc.sql("""
                SELECT COUNT(*) FROM pg_tables
                WHERE schemaname = 'public' AND tablename = ANY (string_to_array(current_setting('ledger.tables'), ','))
                """).query(Long.class).single();
        jdbc.sql("""
                DO $$
                DECLARE
                  moving RECORD;
                BEGIN
                  FOR moving IN
                    SELECT tablename FROM pg_tables
                    WHERE schemaname = 'public' AND tablename = ANY (string_to_array(current_setting('ledger.tables'), ','))
                    ORDER BY tablename
                  LOOP
                    EXECUTE format('ALTER TABLE public.%I SET SCHEMA %I', moving.tablename, current_setting('ledger.schema'));
                  END LOOP;
                END
                $$
                """).update();
        return Math.toIntExact(present);
    }

    /**
     * Lets the owners of the tables in the named schema use it. The database checks a foreign key with the rights of the owner of
     * a table, and an account that only inherits the rights of that owner becomes the owner of the schema it makes: the owner of
     * the tables could then not reach them, and the first file that adds a foreign key would be refused.
     */
    public void grantSchemaUsageToTableOwners() {
        jdbc.sql("""
                DO $$
                DECLARE
                  owning RECORD;
                BEGIN
                  FOR owning IN
                    SELECT DISTINCT tableowner FROM pg_tables WHERE schemaname = current_setting('ledger.schema')
                  LOOP
                    EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', current_setting('ledger.schema'), owning.tableowner);
                  END LOOP;
                END
                $$
                """).update();
    }

    /**
     * Makes the named schema the default schema of the database for every new session of every account
     * ({@code ALTER DATABASE ... SET search_path}), so that the tools of the database system find the tables of the ledger
     * without being told the schema.
     */
    public void makeNamedSchemaTheDatabaseDefault() {
        jdbc.sql("""
                DO $$
                BEGIN
                  EXECUTE format('ALTER DATABASE %I SET search_path TO %I', current_database(), current_setting('ledger.schema'));
                END
                $$
                """).update();
    }

    /**
     * The {@code search_path} that the database itself gives every new session ({@code ALTER DATABASE ... SET search_path}), as it
     * is stored; empty when the database sets none.
     */
    public Optional<String> databaseDefaultSearchPath() {
        return jdbc.sql("""
                SELECT substring(setting FROM char_length('search_path=') + 1) FROM pg_db_role_setting s
                JOIN pg_database d ON d.oid = s.setdatabase
                CROSS JOIN LATERAL unnest(s.setconfig) AS setting
                WHERE d.datname = current_database() AND s.setrole = 0 AND setting LIKE 'search_path=%'
                """).query(String.class).optional();
    }

    /**
     * Lets the account use the schema of the connection ({@code GRANT USAGE ON SCHEMA}). The name is folded to lower case, as
     * the database folds an unquoted identifier, so the grant names the account that the template names.
     */
    public void grantSchemaUsage(String account) {
        jdbc.sql("SELECT set_config('ledger.grantee', lower(:account), true)").param("account", account)
                .query(String.class).single();
        jdbc.sql("""
                DO $$
                BEGIN
                  EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', current_schema(), current_setting('ledger.grantee'));
                END
                $$
                """).update();
    }
}
