// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.system;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import lombok.RequiredArgsConstructor;
import org.veridger.testing.database.TestDatabaseSettings;
import org.veridger.testplatform.database.HeldTransaction;

/**
 * The owner account of the test database for the checks of the system test: <b>one connection at a time</b>, opened for one
 * call and closed at its end. The shared pool of {@code TestDatabase} (six connections) is not used: the server, the command
 * line tools and this class together stay far below the limit of 10 connections of an account. The password is read through
 * {@link TestDatabaseSettings} and goes to the driver only; when the settings have no password file the driver reads the
 * pass file of the user.
 */
@RequiredArgsConstructor
final class OwnerDatabase {

    private static final String SET_SCHEMA_VAR = "SELECT pg_catalog.set_config('ledger.schema', ?, true)";
    private static final String SET_SCHEMA_AND_TABLE_VARS =
            "SELECT pg_catalog.set_config('ledger.schema', ?, true), pg_catalog.set_config('ledger.table', ?, true)";
    private static final String SET_SCHEMA_SEARCH_PATH =
            "SELECT pg_catalog.set_config('search_path', pg_catalog.quote_ident(?), true)";
    private static final String DROP_SCHEMA_IF_EXISTS =
            "DO $$ BEGIN EXECUTE pg_catalog.format('DROP SCHEMA IF EXISTS %I CASCADE', "
                    + "pg_catalog.current_setting('ledger.schema')); END $$";
    private static final String COMPUTE_TABLE_DIGEST =
            "DO $$ DECLARE v_digest text; BEGIN "
                    + "EXECUTE pg_catalog.format('SELECT md5(COALESCE(string_agg(t::text, chr(10) ORDER BY t::text), '''')) FROM %I.%I t', "
                    + "pg_catalog.current_setting('ledger.schema'), pg_catalog.current_setting('ledger.table')) INTO v_digest; "
                    + "PERFORM pg_catalog.set_config('ledger.digest', v_digest, true); END $$";
    private static final String READ_TABLE_DIGEST = "SELECT pg_catalog.current_setting('ledger.digest')";
    private static final String SELECT_TABLE_NAMES =
            "SELECT table_name FROM information_schema.tables WHERE table_schema = ?";
    private static final String SELECT_BASE_TABLE_NAMES =
            "SELECT table_name FROM information_schema.tables WHERE table_schema = ? AND table_type = 'BASE TABLE' ORDER BY table_name";
    private static final String SELECT_TABLE_PRIVILEGES =
            "SELECT privilege_type FROM information_schema.table_privileges WHERE table_schema = ? AND table_name = ? AND grantee = ?";
    private static final String SELECT_SCHEMA_HISTORY =
            "SELECT version, attempt, script, digest, applied_at, outcome FROM schema_history ORDER BY version, attempt";
    private static final String SELECT_ISSUE_SNAPSHOT =
            "SELECT title, status, severity, category, version FROM issue WHERE id = ?";
    private static final String SELECT_TASK_SNAPSHOT = "SELECT title, state, version FROM task WHERE id = ?";
    private static final String SELECT_SPEC_SNAPSHOT = "SELECT title, status, version FROM spec WHERE id = ?";
    private static final String SELECT_ISSUES_SUMMARY = "SELECT title, version FROM issue WHERE project_id = ?";
    private static final String SELECT_TASKS_SUMMARY = "SELECT state, version FROM task WHERE project_id = ?";
    private static final String SELECT_SPECS_SUMMARY = "SELECT status, version FROM spec WHERE project_id = ?";
    private static final String SELECT_DELIVERABLES_SUMMARY = "SELECT target_entity, kind, deliverable_ref FROM deliverable WHERE target_id IN "
                    + "(SELECT id FROM spec WHERE project_id = ? UNION ALL SELECT id FROM task WHERE project_id = ? "
                    + "UNION ALL SELECT id FROM issue WHERE project_id = ?)";
    private static final String SELECT_HISTORY_ENTRIES =
            "SELECT op, entity, operation_key, before_data FROM history WHERE author_id IN (?, ?) ORDER BY id";
    private static final String SELECT_HISTORY_IDS = "SELECT id FROM history";
    private static final String SELECT_HISTORY_IDS_AND_OPERATION_KEYS = "SELECT id, operation_key FROM history ORDER BY id";
    private static final String SELECT_REQUEST_RECEIPTS_SUMMARY =
            "SELECT operation_key, operation FROM request_receipt WHERE author_id IN (?, ?) ORDER BY created_at, operation_key";
    private static final String SELECT_REQUEST_RECEIPT_KEYS = "SELECT operation_key FROM request_receipt";
    private static final String SELECT_REQUEST_RECEIPT_KEYS_ORDERED =
            "SELECT operation_key FROM request_receipt ORDER BY operation_key";

    private final TestDatabaseSettings settings;

    /** Drops {@code schema} and its dependents if it exists, using transaction-local identifier formatting. */
    void dropSchemaIfExists(String schema) {
        runInTransaction(connection -> {
            try (PreparedStatement args = connection.prepareStatement(SET_SCHEMA_VAR);
                    Statement statement = connection.createStatement()) {
                args.setString(1, schema);
                executeSetting(args);
                statement.execute(DROP_SCHEMA_IF_EXISTS);
            }
        });
    }

    /** Computes the MD5 digest over the ordered text representation of every row in {@code schema.table}. */
    String tableDigest(String schema, String table) {
        return inTransaction(connection -> {
            try (PreparedStatement args = connection.prepareStatement(SET_SCHEMA_AND_TABLE_VARS);
                    Statement statement = connection.createStatement();
                    PreparedStatement read = connection.prepareStatement(READ_TABLE_DIGEST)) {
                args.setString(1, schema);
                args.setString(2, table);
                executeSetting(args);
                statement.execute(COMPUTE_TABLE_DIGEST);
                return singleValue(readRows(read), "table digest for " + schema + "." + table);
            }
        });
    }

    /** Every table name reported by {@code information_schema.tables} in {@code schema}. */
    List<String> tableNames(String schema) {
        return withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TABLE_NAMES)) {
                statement.setString(1, schema);
                return readSingleColumn(statement);
            }
        });
    }

    /** Ordered base table names in {@code schema}. */
    List<String> baseTableNames(String schema) {
        return withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_BASE_TABLE_NAMES)) {
                statement.setString(1, schema);
                return readSingleColumn(statement);
            }
        });
    }

    /** Privileges granted to {@code grantee} on {@code schema.table}. */
    List<String> tablePrivileges(String schema, String table, String grantee) {
        return withConnection(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TABLE_PRIVILEGES)) {
                statement.setString(1, schema);
                statement.setString(2, table);
                statement.setString(3, grantee);
                return readSingleColumn(statement);
            }
        });
    }

    /** Ordered {@code version, attempt, script, digest, applied_at, outcome} rows from {@code schema_history}. */
    List<Map<String, String>> schemaHistory(String schema) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_SCHEMA_HISTORY)) {
                return readRows(statement);
            }
        });
    }

    /** Single issue snapshot ({@code title, status, severity, category, version}). */
    Map<String, String> issueSnapshot(String schema, String issueId) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_ISSUE_SNAPSHOT)) {
                statement.setString(1, issueId);
                return singleRow(readRows(statement), "issue snapshot for " + issueId);
            }
        });
    }

    /** Single task snapshot ({@code title, state, version}). */
    Map<String, String> taskSnapshot(String schema, String taskId) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TASK_SNAPSHOT)) {
                statement.setString(1, taskId);
                return singleRow(readRows(statement), "task snapshot for " + taskId);
            }
        });
    }

    /** Single spec snapshot ({@code title, status, version}). */
    Map<String, String> specSnapshot(String schema, String specId) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_SPEC_SNAPSHOT)) {
                statement.setString(1, specId);
                return singleRow(readRows(statement), "spec snapshot for " + specId);
            }
        });
    }

    /** {@code title, version} rows from {@code issue} of a project. */
    List<Map<String, String>> issuesSummary(String schema, String projectId) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_ISSUES_SUMMARY)) {
                statement.setString(1, projectId);
                return readRows(statement);
            }
        });
    }

    /** {@code state, version} rows from {@code task} of a project. */
    List<Map<String, String>> tasksSummary(String schema, String projectId) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_TASKS_SUMMARY)) {
                statement.setString(1, projectId);
                return readRows(statement);
            }
        });
    }

    /** {@code status, version} rows from {@code spec} of a project. */
    List<Map<String, String>> specsSummary(String schema, String projectId) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_SPECS_SUMMARY)) {
                statement.setString(1, projectId);
                return readRows(statement);
            }
        });
    }

    /** {@code target_entity, kind, deliverable_ref} rows of the deliverables of a project. */
    List<Map<String, String>> deliverablesSummary(String schema, String projectId) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_DELIVERABLES_SUMMARY)) {
                for (int parameter = 1; parameter <= 3; parameter++) {
                    statement.setString(parameter, projectId);
                }
                return readRows(statement);
            }
        });
    }

    /** Ordered {@code op, entity, operation_key, before_data} rows that two authors wrote into {@code history}. */
    List<Map<String, String>> historyEntries(String schema, String author, String secondAuthor) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_HISTORY_ENTRIES)) {
                statement.setString(1, author);
                statement.setString(2, secondAuthor);
                return readRows(statement);
            }
        });
    }

    /** {@code id} rows from {@code history}. */
    List<Map<String, String>> historyIds(String schema) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_HISTORY_IDS)) {
                return readRows(statement);
            }
        });
    }

    /** Ordered {@code id, operation_key} rows from {@code history}. */
    List<Map<String, String>> historyIdsAndOperationKeys(String schema) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_HISTORY_IDS_AND_OPERATION_KEYS)) {
                return readRows(statement);
            }
        });
    }

    /** Ordered {@code operation_key, operation} rows of the receipts of two authors. */
    List<Map<String, String>> requestReceiptsSummary(String schema, String author, String secondAuthor) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_REQUEST_RECEIPTS_SUMMARY)) {
                statement.setString(1, author);
                statement.setString(2, secondAuthor);
                return readRows(statement);
            }
        });
    }

    /** {@code operation_key} rows from {@code request_receipt}. */
    List<Map<String, String>> requestReceiptKeys(String schema) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_REQUEST_RECEIPT_KEYS)) {
                return readRows(statement);
            }
        });
    }

    /** Ordered {@code operation_key} rows from {@code request_receipt}. */
    List<Map<String, String>> requestReceiptKeysOrdered(String schema) {
        return withSchema(schema, connection -> {
            try (PreparedStatement statement = connection.prepareStatement(SELECT_REQUEST_RECEIPT_KEYS_ORDERED)) {
                return readRows(statement);
            }
        });
    }

    /** Whether a schema of this name exists. */
    boolean schemaExists(String schema) {
        return withConnection(connection -> {
            try (ResultSet found = connection.getMetaData().getSchemas(null, schema)) {
                while (found.next()) {
                    if (schema.equals(found.getString("TABLE_SCHEM"))) {
                        return true;
                    }
                }
                return false;
            }
        });
    }

    private interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    private interface VoidWork {
        void run(Connection connection) throws SQLException;
    }

    private static List<Map<String, String>> readRows(PreparedStatement statement) throws SQLException {
        List<Map<String, String>> rows = new ArrayList<>();
        try (ResultSet result = statement.executeQuery()) {
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                Map<String, String> row = new LinkedHashMap<>();
                for (int column = 1; column <= columns; column++) {
                    row.put(result.getMetaData().getColumnLabel(column).toLowerCase(Locale.ROOT),
                            result.getString(column));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static List<String> readSingleColumn(PreparedStatement statement) throws SQLException {
        List<String> values = new ArrayList<>();
        try (ResultSet result = statement.executeQuery()) {
            while (result.next()) {
                values.add(result.getString(1));
            }
        }
        return values;
    }

    private static Map<String, String> singleRow(List<Map<String, String>> rows, String description) {
        if (rows.size() != 1) {
            throw new IllegalStateException("expected one row, got " + rows.size() + " for: " + description);
        }
        return rows.getFirst();
    }

    private static String singleValue(List<Map<String, String>> rows, String description) {
        return singleRow(rows, description).values().iterator().next();
    }

    private static void executeSetting(PreparedStatement statement) throws SQLException {
        try (ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new IllegalStateException("database session setting returned no row");
            }
        }
    }

    private <T> T withSchema(String schema, Work<T> work) {
        return inTransaction(connection -> {
            try (PreparedStatement searchPath = connection.prepareStatement(SET_SCHEMA_SEARCH_PATH)) {
                searchPath.setString(1, schema);
                executeSetting(searchPath);
            }
            return work.run(connection);
        });
    }

    private <T> T inTransaction(Work<T> work) {
        return withConnection(connection -> {
            try (HeldTransaction held = HeldTransaction.on(connection)) {
                T result = work.run(connection);
                held.commit();
                return result;
            }
        });
    }

    private void runInTransaction(VoidWork work) {
        try (HeldTransaction held = HeldTransaction.on(openConnection())) {
            work.run(held.connection());
            held.commit();
        } catch (SQLException failure) {
            throw databaseFailure(failure);
        }
    }

    private <T> T withConnection(Work<T> work) {
        try (Connection connection = openConnection()) {
            return work.run(connection);
        } catch (SQLException failure) {
            throw databaseFailure(failure);
        }
    }

    private Connection openConnection() throws SQLException {
        Properties properties = new Properties();
        properties.setProperty("user", settings.user());
        settings.ownerPassword().ifPresent(password -> properties.setProperty("password", password));
        // the message of a failure names the URL and the account (a setting), never the password
        return DriverManager.getConnection(settings.url(), properties);
    }

    private IllegalStateException databaseFailure(SQLException failure) {
        return new IllegalStateException("the test database refused a check of the system test (account "
                + settings.user() + ", " + settings.url() + "): " + failure.getMessage(), failure);
    }
}
