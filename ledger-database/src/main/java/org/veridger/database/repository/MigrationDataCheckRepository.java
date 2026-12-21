// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The data checks that run before a schema file that moves rows from one shape into another: each counts the rows that the file
 * would drop, leave unreachable or orphan. A schema file that was released stays as it was applied (its digest is in
 * {@code schema_history}), so a file that would lose rows on some data cannot be corrected in place; its checks stop the run before
 * the file starts instead, and the operator decides what happens to those rows. The checks only read; they are plain ANSI queries on
 * the tables that exist just before their file.
 *
 * <ul>
 * <li>{@code V59__test_case_alias_project_keys.sql} keys the cases of an alias by their project and requires a title and a
 *     purpose that are more than blanks. The checks count the aliases that name a case of another project and the cases whose
 *     kind, title or purpose is only blanks, which the new keys and the new check would refuse.
 * </ul>
 *
 * <p>The checks only hold when nothing writes the tables they read between the check and the statements of the file. So before
 * the checks the migrator locks those tables against writes of other transactions ({@link #lockTablesOf}), inside the attempt of the
 * file, and the lock is held until the attempt ends: a service of an earlier release that still runs waits for the attempt, and a
 * row it wrote before the lock is committed before the checks read ({@link SqlBuilder#generateWriteLock(String)}).
 */
@Repository
public class MigrationDataCheckRepository {

    /** A check that found rows: its name and how many. */
    public record Conflict(String check, long rows) {
    }

    private enum Check {
        ALIAS_OTHER_PROJECT("test_case_alias.case_other_project", """
                SELECT COUNT(*) FROM test_case_alias a
                WHERE NOT EXISTS (SELECT 1 FROM test_case tc WHERE tc.project_id = a.project_id AND tc.id = a.old_case_id)
                   OR NOT EXISTS (SELECT 1 FROM test_case tc WHERE tc.project_id = a.project_id AND tc.id = a.new_case_id)
                """),
        TEST_CASE_BLANK_TEXT("test_case.blank_text", """
                SELECT COUNT(*) FROM test_case tc
                WHERE tc.kind_code SIMILAR TO ' *' OR tc.title SIMILAR TO ' *' OR tc.purpose SIMILAR TO ' *'
                """);

        private final String checkName;
        private final String sql;

        Check(String checkName, String sql) {
            this.checkName = checkName;
            this.sql = sql;
        }
    }

    /**
     * The tables whose rows the checks of each file read (in one fixed order, so that two runners would lock them in the same
     * order).
     */
    private static final Map<String, List<SqlBuilder.LockTable>> TABLES = Map.of(
            "V59__test_case_alias_project_keys.sql", List.of(SqlBuilder.LockTable.TEST_CASE,
                    SqlBuilder.LockTable.TEST_CASE_ALIAS));

    private static final Map<String, List<Check>> CHECKS = Map.of(
            "V59__test_case_alias_project_keys.sql", List.of(
                    Check.ALIAS_OTHER_PROJECT,
                    Check.TEST_CASE_BLANK_TEXT));

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public MigrationDataCheckRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /**
     * Locks the tables that the checks of the schema file of this name read against writes of other transactions, until the
     * transaction of the caller ends (nothing for most files). Reads of other transactions go on.
     */
    public void lockTablesOf(String fileName) {
        TABLES.getOrDefault(fileName, List.of()).forEach(table -> sqlBuilder.lockTable(jdbc, table));
    }

    /** Runs the checks of the schema file of this name (none for most files) and returns the ones that found rows, in order. */
    public List<Conflict> conflictsBefore(String fileName) {
        List<Conflict> found = new ArrayList<>();
        for (Check check : CHECKS.getOrDefault(fileName, List.of())) {
            long rows = jdbc.sql(check.sql).query(Long.class).single();
            if (rows > 0) {
                found.add(new Conflict(check.checkName, rows));
            }
        }
        return found;
    }
}
