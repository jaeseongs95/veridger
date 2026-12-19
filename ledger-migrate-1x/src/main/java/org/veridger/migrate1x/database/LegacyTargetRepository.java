// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.migrate1x.database;

import java.sql.BatchUpdateException;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.veridger.database.repository.SchemaHistoryRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.schema.HistoryOwnerKeyFill;
import org.veridger.database.schema.HistoryProjectIdFill;
import org.veridger.database.schema.WorkRuleFill;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.rule.OwnerAction;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.SqlTypeValue;
import org.springframework.jdbc.core.StatementCreatorUtils;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The write side of the legacy import, in the new schema: the statements that tell whether the schema already holds
 * ledger data, what its columns accept, that insert a copied row, and that read the rows back for the comparison. Every
 * method runs in the transaction of the caller (the import service), so the whole import is one transaction. The copied rows
 * are written in JDBC batches through Spring's {@link JdbcTemplate} (at most {@link #BATCH} rows per call, in the order given),
 * the other statements through its {@link JdbcClient}; the times are bound as UTC ({@link UtcTime}), like every other write of
 * this module. A row is a {@link LegacyRow} in the column order of {@link LegacyTable#targetColumns()}.
 */
@Repository
public class LegacyTargetRepository {

    /**
     * The tables whose rows are ledger data: every copied table except the common codes (a fresh installation seeds some),
     * and the table of the session keys, which only the new schema has. A schema in which none of them has a row, and in which
     * no import has run ({@link #EARLIER_IMPORT}), is one that only {@code migrate} and {@code setup} have prepared.
     */
    private static final List<String> DATA_TABLES = dataTables();

    /** The table of the owner's audit trail, which only the new schema has: it is counted only for the operation IMPORT. */
    private static final String OWNER_AUDIT = "owner_audit";

    /**
     * Where an earlier import shows: the audit row of the operation IMPORT. Every other operation of the owner that makes ledger
     * data leaves its row in a table that is counted anyway ({@code GRANT_ISSUED} and {@code GRANT_REVOKED} a grant,
     * {@code KEY_*} a session key, {@code PROJECT_ADDED} a project), and the ones that make none ({@code CODE_SET} of the seed that
     * {@code setup} adds, {@code DRIVER_REGISTERED}) must not stop the import: the order of the installation is the install
     * (which runs {@code setup}) and then the import.
     */
    private static final String EARLIER_IMPORT = "SELECT COUNT(*) FROM " + OWNER_AUDIT + " WHERE operation = ?";

    /**
     * The most rows the caller hands to one {@link #insertAll} or {@link #putCommonCodes} call: one JDBC batch, so a table of N
     * rows costs about N / BATCH round trips instead of N.
     */
    public static final int BATCH = 500;

    /** The common code columns that are not its key ({@code code_group}, {@code code}): what a code of the same key gets. */
    private static final List<LegacyColumn> CODE_VALUES = LegacyTable.COMMON_CODE.targetColumns()
            .subList(2, LegacyTable.COMMON_CODE.targetColumns().size());

    /** The key columns of a common code. */
    private static final List<LegacyColumn> CODE_KEY = LegacyTable.COMMON_CODE.targetColumns().subList(0, 2);

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final DataSource dataSource;
    private final SqlBuilder sqlBuilder;

    public LegacyTargetRepository(JdbcClient jdbc, JdbcTemplate batchJdbc, DataSource dataSource, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
        this.dataSource = dataSource;
        this.sqlBuilder = sqlBuilder;
    }

    private static List<String> names(List<LegacyColumn> columns) {
        return columns.stream().map(LegacyColumn::name).toList();
    }

    static List<String> dataTables() {
        List<String> names = new ArrayList<>();
        for (LegacyTable table : LegacyTable.values()) {
            if (!table.targetMayHoldOtherRows()) {
                names.add(table.targetName());
            }
        }
        names.add("spec");
        names.add("issue_spec");
        names.add("spec_task");
        names.add("milestone");
        names.add("milestone_item");
        names.add("criterion_version_link");
        names.add("adr");
        names.add("adr_link");
        names.add("verification");
        names.add("verification_target");
        names.add("verification_item");
        names.add("verification_evidence");
        names.add("verification_retraction");
        names.add("verification_waiver");
        names.add("attachment");
        names.add("attachment_file");
        names.add("project_attr");
        names.add("test_case_seq");
        names.add("test_case");
        names.add("test_case_milestone");
        names.add("test_case_alias");
        names.add("test_selector");
        names.add("test_scope_member");
        names.add("test_run");
        names.add("test_run_shard");
        names.add("test_result");
        names.add("test_case_state");
        names.add("test_ms_summary");
        names.add("test_case_waiver");
        names.add("test_completion_waiver");
        names.add("test_ingest");
        names.add("test_ingest_file");
        names.add("test_ci_token");
        names.add("test_oidc_trust");
        names.add("test_oidc_jti");
        names.add("test_ci_exchange");
        names.add("code_namespace");
        names.add("work_rule_set");
        names.add("work_rule_set_project");
        names.add("work_rule");
        names.add("work_rule_ver");
        names.add("work_rule_ver_phase");
        names.add("work_rule_rev");
        names.add("work_rule_rev_item");
        names.add("project_rules_head");
        names.add("project_rules_rev");
        names.add("project_rules_rev_set");
        names.add("work_rule_proposal");
        names.add("work_rule_draft");
        names.add("work_rule_ack");
        names.add("work_rule_waiver");
        names.add("issue_rule_link");
        names.add("upload_staging");
        names.add("request_receipt");
        names.add("ledger_session");
        names.add("session_key");
        names.add("session_token");
        names.add("grant_preset");
        names.add("grant_preset_scope");
        names.add("host_key");
        names.add("oauth_client");
        names.add("oauth_auth_code");
        names.add("oauth_token_family");
        names.add("oauth_refresh_token");
        names.add("oauth_pending_consent");
        return List.copyOf(names);
    }

    private static String countSql(String table) {
        return "SELECT COUNT(*) FROM " + table;
    }

    /**
     * The tables of the new schema that already hold ledger data, in the order of the copy, and {@code owner_audit} last when
     * an earlier import left its row. Empty on a schema that only {@code migrate} and {@code setup} have prepared (the seed codes
     * of {@code common_code} and the audit rows of the operator actions that make no ledger data do not count).
     */
    public List<String> tablesWithData() {
        List<String> found = new ArrayList<>();
        for (String table : DATA_TABLES) {
            Long rows = jdbc.sql(countSql(table)).query(Long.class).single();
            if (rows > 0) {
                found.add(table);
            }
        }
        Long imports = jdbc.sql(EARLIER_IMPORT).param(OwnerAction.IMPORT.name()).query(Long.class).single();
        if (imports > 0) {
            found.add(OWNER_AUDIT);
        }
        return found;
    }

    /**
     * What the database says about the columns of the table: whether a column accepts NULL and how long a text column is.
     * Read from the JDBC metadata, so the answer is the schema's own and cannot drift from the schema files.
     */
    public Map<String, ColumnRule> columnRules(LegacyTable table) {
        return SchemaHistoryRepository.inspect(dataSource, metaData -> {
            Map<String, ColumnRule> rules = new HashMap<>();
            Connection connection = metaData.getConnection();
            try (ResultSet columns = metaData.getColumns(connection.getCatalog(), connection.getSchema(),
                    SchemaHistoryRepository.fold(metaData, table.targetName()), null)) {
                while (columns.next()) {
                    boolean text = columns.getInt("DATA_TYPE") == Types.VARCHAR
                            || columns.getInt("DATA_TYPE") == Types.CHAR;
                    rules.put(columns.getString("COLUMN_NAME").toLowerCase(Locale.ROOT),
                            new ColumnRule(columns.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls,
                                    text ? columns.getInt("COLUMN_SIZE") : 0));
                }
            }
            return Map.copyOf(rules);
        });
    }

    /**
     * Inserts the rows of the table, in the order given, as one JDBC batch (a time value is stored as UTC). The caller hands at
     * most {@link #BATCH} rows and writes the tables a row refers to first.
     *
     * @throws LegacyRowWriteException the new schema refused a row: the table, the batch and the row where the driver tells it
     */
    public void insertAll(LegacyTable table, List<LegacyRow> rows) {
        write(table, rows, batch -> batchJdbc.batchUpdate(table.targetInsert(), batch, batch.size(),
                (statement, row) -> bind(statement, table.targetColumns(), row)));
    }

    /**
     * Sets the common codes: the row of the same key (a code that a fresh installation seeds, or one set earlier in the list) is
     * overwritten with the legacy values, any other code is inserted. One upsert of the product ({@link SqlBuilder#generateUpsert})
     * per code, as one JDBC batch; of codes that the list gives twice the last one is written, which is what writing them in
     * order leaves (and an upsert batch that a driver rewrites into one statement may not touch a row twice).
     *
     * @throws LegacyRowWriteException the new schema refused a row: the table, the batch and the row where the driver tells it
     */
    public void putCommonCodes(List<LegacyRow> rows) {
        Map<List<String>, LegacyRow> lastOfKey = new LinkedHashMap<>();
        for (LegacyRow row : rows) {
            // the key columns are NOT NULL: the validation refused a row without them before anything is written
            List<String> key = List.of(Objects.requireNonNull(row.text(CODE_KEY.getFirst().name()), "code_group"),
                    Objects.requireNonNull(row.text(CODE_KEY.get(1).name()), "code"));
            lastOfKey.remove(key);
            lastOfKey.put(key, row);
        }
        List<LegacyColumn> columns = LegacyTable.COMMON_CODE.targetColumns();
        String upsert = sqlBuilder.generateUpsert(LegacyTable.COMMON_CODE.targetName(), names(columns), names(CODE_KEY),
                names(CODE_VALUES));
        NamedParameterJdbcTemplate named = new NamedParameterJdbcTemplate(batchJdbc);
        write(LegacyTable.COMMON_CODE, List.copyOf(lastOfKey.values()), batch -> named.batchUpdate(upsert,
                batch.stream().map(row -> parameters(columns, row)).toArray(SqlParameterSource[]::new)));
    }

    /** The named parameters of a row: each column by its name, a time as UTC, a null with the SQL type of its column. */
    private static SqlParameterSource parameters(List<LegacyColumn> columns, LegacyRow row) {
        MapSqlParameterSource parameters = new MapSqlParameterSource();
        for (LegacyColumn column : columns) {
            Object value = row.get(column.name());
            if (value == null) {
                parameters.addValue(column.name(), null, column.kind().sqlType());
            } else if (value instanceof Instant instant) {
                parameters.addValue(column.name(), UtcTime.toDb(instant));
            } else {
                parameters.addValue(column.name(), value);
            }
        }
        return parameters;
    }

    /**
     * Runs {@code batch} on the rows: one statement per row as one JDBC batch. A failure names the table and the batch (the keys
     * of its first and its last row), and the row when the update counts of the driver tell it ({@link #failedIndex}); the
     * database error, the cause, names the row in its own words as it did for a write of the row alone. The import fails, and
     * its transaction rolls back.
     */
    private void write(LegacyTable table, List<LegacyRow> rows, Consumer<List<LegacyRow>> batch) {
        if (rows.isEmpty()) {
            return;
        }
        try {
            batch.accept(rows);
        } catch (DataAccessException failure) {
            int failed = failedIndex(failure, rows.size());
            throw new LegacyRowWriteException(table, failed < 0 ? List.of() : key(table, rows.get(failed)),
                    key(table, rows.getFirst()), key(table, rows.getLast()), failure);
        }
    }

    /**
     * The index of the row of the batch that failed, as the update counts of the {@link BatchUpdateException} tell it (JDBC,
     * {@code Statement.executeBatch}): fewer counts than rows when the driver stopped at the failed row, or exactly one
     * {@link Statement#EXECUTE_FAILED} when it went on. Minus one when they do not tell it: no such exception, or every row
     * marked failed (what a driver reports when the failure aborts the transaction, as PostgreSQL's does).
     */
    static int failedIndex(Throwable failure, int rows) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof BatchUpdateException batch) {
                int[] counts = batch.getUpdateCounts();
                if (counts == null) {
                    return -1;
                }
                if (counts.length < rows) {
                    return counts.length;
                }
                int failed = -1;
                for (int i = 0; i < counts.length; i++) {
                    if (counts[i] == Statement.EXECUTE_FAILED) {
                        if (failed >= 0) {
                            return -1;
                        }
                        failed = i;
                    }
                }
                return failed;
            }
        }
        return -1;
    }

    /** The key of the row in the new table, {@code column=value} per key column. */
    private static List<String> key(LegacyTable table, LegacyRow row) {
        return table.targetKey().stream().map(column -> column + "=" + row.get(column)).toList();
    }

    /**
     * Sets {@code history.owner_key} of the copied history rows with the statements that the schema file {@code V28} runs on the
     * rows that exist when it adds the column ({@link HistoryOwnerKeyFill}), and then fills {@code history.project_id} via
     * {@link #fillHistoryProjects()}. The owner and project columns are derived (1.x has no such data), so they are no columns
     * of the catalogue and no part of the digest.
     */
    public void fillHistoryOwners() {
        for (String statement : HistoryOwnerKeyFill.statements()) {
            jdbc.sql(statement).update();
        }
        fillHistoryProjects();
    }

    /**
     * Sets {@code history.project_id} of the copied history rows with the statements that the schema file {@code V30} runs on
     * the rows that exist when it adds the column ({@link HistoryProjectIdFill}).
     */
    public void fillHistoryProjects() {
        for (String statement : HistoryProjectIdFill.statements()) {
            jdbc.sql(statement).update();
        }
    }

    /**
     * Backfills generation-1 {@code ledger_session} rows for every imported {@code session_grant} author using the same
     * rules as schema migration V23 ({@code session_no = 1}, {@code use_yn = 'Y'} while any grant is unrevoked,
     * {@code del_yn = 'N'}, {@code history_after_id = 0}), so imported sessions appear in session listings and support
     * revoke/delete operations.
     */
    public void fillLedgerSessions() {
        jdbc.sql("""
                INSERT INTO ledger_session (author_id, session_no, alias, use_yn, del_yn, history_after_id, opened_at)
                SELECT g.author_id, 1, NULL,
                  CASE WHEN MAX(CASE WHEN g.revoked_at IS NULL THEN 1 ELSE 0 END) = 1 THEN 'Y' ELSE 'N' END,
                  'N', 0, NULL
                FROM session_grant g
                GROUP BY g.author_id
                """).update();
    }

    /**
     * Backfills {@code code_namespace}, PROJECT {@code work_rule_set}, and rev-0 {@code project_rules_head} rows for every
     * imported project using the exact backfill statements extracted from the schema migration ({@link WorkRuleFill}).
     */
    public void fillWorkRules() {
        for (String statement : WorkRuleFill.statements()) {
            jdbc.sql(statement).update();
        }
    }

    /**
     * Verifies that every imported project has its {@code code_namespace} reservation, PROJECT {@code work_rule_set}, and
     * rev-0 {@code project_rules_head} row after {@link #fillWorkRules()}.
     */
    public void verifyWorkRuleBackfill() {
        List<String> missingNamespace = projectIds("""
                SELECT p.id FROM project p
                WHERE NOT EXISTS (
                    SELECT 1 FROM code_namespace n
                    WHERE n.code = p.code AND n.kind = 'PROJECT'
                )
                ORDER BY p.id
                """);
        List<String> missingSet = projectIds("""
                SELECT p.id FROM project p
                WHERE NOT EXISTS (
                    SELECT 1 FROM work_rule_set s
                    WHERE s.set_code = p.code AND s.kind = 'PROJECT' AND s.project_id = p.id
                )
                ORDER BY p.id
                """);
        List<String> missingHead = projectIds("""
                SELECT p.id FROM project p
                WHERE NOT EXISTS (
                    SELECT 1 FROM project_rules_head h
                    WHERE h.project_id = p.id AND h.rev_no = 0
                )
                ORDER BY p.id
                """);
        if (!missingNamespace.isEmpty() || !missingSet.isEmpty() || !missingHead.isEmpty()) {
            throw new InfrastructureException(InfrastructureCode.INTEGRITY_VIOLATION, List.of(
                    "work_rule_backfill",
                    String.join(",", missingNamespace),
                    String.join(",", missingSet),
                    String.join(",", missingHead)));
        }
    }

    /** The ids of a query on the project key ({@code p.id}, the primary key: never null). */
    private List<String> projectIds(String sql) {
        return jdbc.sql(sql).query(String.class).list().stream().<String>map(Objects::requireNonNull).toList();
    }

    /**
     * Makes the milestone {@code id} named {@code name} in {@code project} unless it is there: the milestone of the release of an
     * imported criterion, made before the criterion that refers to it. Its sort order is temporary (zero or below, distinct in
     * the project: zero minus the number of milestones the project holds); the import numbers the milestones of every project
     * at its end, as {@code ledger-cli migrate} numbers those of an upgrade.
     */
    public void ensureImportedMilestone(String project, String id, String name) {
        boolean present = jdbc.sql("SELECT COUNT(*) FROM milestone WHERE project_id = :project AND id = :id")
                .param("project", project).param("id", id).query(Long.class).single() > 0;
        if (!present) {
            jdbc.sql("""
                    INSERT INTO milestone (id, project_id, name, description, status, sort_order)
                    SELECT :id, :project, :name, NULL, 'ACTIVE', 0 - COUNT(*) FROM milestone WHERE project_id = :project
                    """).param("id", id).param("project", project).param("name", name).update();
            jdbc.sql("""
                    INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count,
                        not_run_count, waived_count, publish_seq, version)
                    SELECT :project, :id, 0, 0, 0, 0, 0, 0, 0
                    WHERE NOT EXISTS (SELECT 1 FROM test_ms_summary WHERE project_id = :project AND milestone_id = :id)
                    """).param("project", project).param("id", id).update();
        }
    }

    /** Calls the consumer with every row of the table, one row at a time, in no particular order. */
    public void scan(LegacyTable table, Consumer<LegacyRow> consumer) {
        List<LegacyColumn> columns = table.targetColumns();
        jdbc.sql(table.targetSelect()).query((RowCallbackHandler) rs -> consumer.accept(LegacyRow.ofTarget(rs, columns)));
    }

    /** Binds the row to the statement as {@link JdbcClient} binds a positional value, a time as UTC. */
    private static void bind(PreparedStatement statement, List<LegacyColumn> columns, LegacyRow row) throws SQLException {
        for (int i = 0; i < columns.size(); i++) {
            LegacyColumn column = columns.get(i);
            Object value = row.get(column.name());
            if (value == null) {
                StatementCreatorUtils.setParameterValue(statement, i + 1, column.kind().sqlType(), null);
            } else if (value instanceof Instant instant) {
                StatementCreatorUtils.setParameterValue(statement, i + 1, SqlTypeValue.TYPE_UNKNOWN, UtcTime.toDb(instant));
            } else {
                StatementCreatorUtils.setParameterValue(statement, i + 1, SqlTypeValue.TYPE_UNKNOWN, value);
            }
        }
    }
}
