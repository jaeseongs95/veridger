// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.model.ProjectAttrDef;
import org.veridger.domain.value.TestCaseText;

/**
 * The data checks that run before a schema file that moves rows from one shape into another: each counts the rows that the file
 * would drop, leave unreachable or orphan. A schema file that was released stays as it was applied (its digest is in
 * {@code schema_history}), so a file that would lose rows on some data cannot be corrected in place; its checks stop the run before
 * the file starts instead, and the operator decides what happens to those rows. The checks only read the tables that exist just
 * before their file. {@link #takenAttributeNames} is asked earlier, before the first file of a run.
 *
 * <ul>
 * <li>{@code V59__test_case_alias_project_keys.sql} keys the cases of an alias by their project and requires a kind, a title and
 *     a purpose that hold a character other than the blanks of {@link #ONLY_BLANKS}. The checks count the aliases that name a
 *     case of another project and the cases whose kind, title or purpose is empty or holds only such blanks, which the new keys
 *     and the new constraint would refuse.
 * <li>{@code V61__test_case_numbers.sql} turns the selectors by test name or source path into selectors by case number. It can
 *     refuse no row, so it has no check, but its tables are locked: it copies {@code test_selector} and drops the old table, and a
 *     selector written in between would be lost.
 * <li>{@code V62__history_milestones.sql} reads the links of the milestones and the history to tell which milestones each history
 *     row is of. It refuses no row either. A link or a history row written in between would be left out, so the links are locked
 *     first and the history last, in the order in which a write reaches them.
 * <li>{@code V64__test_tags.sql} turns the tags of each case and of the scope selectors into records of the project, whose names
 *     hold {@value TestCaseText#MAX_TAG_NAME} characters. The checks count the cases and the selectors with a longer tag.
 * <li>{@code V80__test_links.sql} moves the selectors of the test scopes and the links of cases to specifications into one table
 *     of links and drops the two tables. It can refuse no row, so it has no check, but both tables are locked: a selector or a link
 *     written in between would be lost.
 * </ul>
 *
 * <p>The checks only hold when nothing writes the tables they read between the check and the statements of the file. So before
 * the checks the migrator locks those tables against writes of other transactions ({@link #lockTablesOf}), inside the attempt of the
 * file, and the lock is held until the attempt ends: a service of an earlier release that still runs waits for the attempt, and a
 * row it wrote before the lock is committed before the checks read ({@link SqlBuilder#lockTable}).
 */
@Repository
@RequiredArgsConstructor
public class MigrationDataCheckRepository {

    /**
     * The pattern ({@code SIMILAR TO}) of an empty text or one of blanks only, the same as in the constraint of V59: the characters
     * that {@code org.veridger.domain.value.VisibleText} strips from the edges of a text, the white space and space separators of
     * Unicode and the fillers that show nothing. A combining mark without a base character is not in it: which characters those are
     * changes with the version of Unicode, so that rule stays with the application.
     */
    static final String ONLY_BLANKS = "[\\u0009-\\u000D\\u001C-\\u0020\\u00A0\\u034F\\u115F\\u1160\\u1680\\u2000-\\u200A"
            + "\\u2028\\u2029\\u202F\\u205F\\u2800\\u3000\\u3164\\uFFA0]*";

    /** A check that found rows, which the file would drop or orphan: its name and how many. */
    public record Conflict(String check, long rows) {
    }

    @RequiredArgsConstructor
    private enum Check {
        ALIAS_OTHER_PROJECT("test_case_alias.case_other_project", """
                SELECT COUNT(*) FROM test_case_alias a
                WHERE NOT EXISTS (SELECT 1 FROM test_case tc WHERE tc.project_id = a.project_id AND tc.id = a.old_case_id)
                   OR NOT EXISTS (SELECT 1 FROM test_case tc WHERE tc.project_id = a.project_id AND tc.id = a.new_case_id)
                """),
        TEST_CASE_BLANK_TEXT("test_case.blank_text", """
                SELECT COUNT(*) FROM test_case tc
                WHERE tc.kind_code SIMILAR TO '%1$s' OR tc.title SIMILAR TO '%1$s' OR tc.purpose SIMILAR TO '%1$s'
                """.formatted(ONLY_BLANKS)),
        TEST_CASE_LONG_TAG("test_case.long_tag",
                "SELECT COUNT(*) FROM test_case WHERE case_tags SIMILAR TO '%[^,]{" + (TestCaseText.MAX_TAG_NAME + 1) + "}%'"),
        TEST_SELECTOR_LONG_TAG("test_selector.long_tag",
                "SELECT COUNT(*) FROM test_selector WHERE pattern_kind = 'TAG' AND CHAR_LENGTH(pattern) > "
                        + TestCaseText.MAX_TAG_NAME);

        private final String checkName;
        private final String sql;
    }

    /**
     * The tables whose rows the checks of each file read or the file itself moves (in one fixed order, so that two runners would
     * lock them in the same order; the selectors before the members, as the change of a test scope writes them).
     */
    private static final Map<String, List<SqlBuilder.LockTable>> TABLES = Map.of(
            "V59__test_case_alias_project_keys.sql", List.of(SqlBuilder.LockTable.TEST_CASE,
                    SqlBuilder.LockTable.TEST_CASE_ALIAS),
            "V61__test_case_numbers.sql", List.of(SqlBuilder.LockTable.TEST_SELECTOR,
                    SqlBuilder.LockTable.TEST_SCOPE_MEMBER),
            "V62__history_milestones.sql", List.of(SqlBuilder.LockTable.MILESTONE,
                    SqlBuilder.LockTable.MILESTONE_CRITERION, SqlBuilder.LockTable.MILESTONE_ITEM,
                    SqlBuilder.LockTable.TEST_CASE_MILESTONE, SqlBuilder.LockTable.HISTORY),
            "V64__test_tags.sql", List.of(SqlBuilder.LockTable.TEST_CASE, SqlBuilder.LockTable.TEST_SELECTOR),
            "V80__test_links.sql", List.of(SqlBuilder.LockTable.TEST_SELECTOR, SqlBuilder.LockTable.TEST_CASE_SPEC));

    private static final Map<String, List<Check>> CHECKS = Map.of(
            "V59__test_case_alias_project_keys.sql", List.of(
                    Check.ALIAS_OTHER_PROJECT,
                    Check.TEST_CASE_BLANK_TEXT),
            "V64__test_tags.sql", List.of(Check.TEST_CASE_LONG_TAG, Check.TEST_SELECTOR_LONG_TAG));

    /**
     * The project attributes that a schema file adds, by file name. An owner can add an attribute of any free name, and these names
     * were free before the file, so a ledger may hold one already; the file would then fail on the key, after the files before it
     * had been applied.
     */
    private static final Map<String, List<String>> ATTRIBUTES_ADDED = Map.of(
            "V78__code_coverage.sql", List.of(ProjectAttrDef.COVERAGE_LINE_MIN, ProjectAttrDef.COVERAGE_BRANCH_MIN),
            "V80__test_links.sql", List.of(ProjectAttrDef.COVERAGE_GATE));

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    /**
     * Locks the tables that the schema file of this name or its checks read against writes of other transactions, until the
     * transaction of the caller ends (nothing for most files). Reads of other transactions go on.
     */
    public void lockTablesOf(String fileName) {
        TABLES.getOrDefault(fileName, List.of()).forEach(table -> sqlBuilder.lockTable(jdbc, table));
    }

    /**
     * The attribute names that the schema files of these names are to add and that an attribute of the ledger holds already, in
     * name order (nothing when none of the files adds one). The table of the definitions has to exist.
     */
    public List<String> takenAttributeNames(List<String> pendingFileNames) {
        List<String> added = pendingFileNames.stream()
                .flatMap(fileName -> ATTRIBUTES_ADDED.getOrDefault(fileName, List.of()).stream()).toList();
        if (added.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("SELECT attr_name FROM project_attr_def WHERE attr_name IN (:names) ORDER BY attr_name")
                .param("names", added)
                .query((rs, _) -> Objects.requireNonNull(rs.getString(1)))
                .list();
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
