// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * <li>{@code V32__unify_milestones.sql} moves the project versions, their item links and the milestone archive flags into
 *     {@code milestone} and {@code milestone_item} and then drops the old tables. It keeps one row per version id and project and
 *     one name per version id; it carries links of issues, specs and tasks only, and the archive flags of known projects. The
 *     checks count every row it would not carry: a version id in two projects, a version id with two names in one project, a
 *     version without project, id or name (or of a project that does not exist), a description that is not the one it keeps, a
 *     link it cannot carry (a criterion link counts only when it names another milestone than the criterion's own), and an
 *     archive flag of a project that does not exist. Rows that hold no item or no version (a link without item id or version id)
 *     carry nothing and are not counted.
 *     A version id in two projects or with two names is given ids of their own first ({@link ProjectVersionIdRepair}, in the same
 *     attempt), so those two checks count only what that repair could not reach. A link of a release criterion to a version
 *     other than its own milestone is settled first when the operator decided so ({@link CriterionVersionLinkRepository}); without
 *     a decision {@code not_carried} counts it.
 * <li>{@code V33__milestone_project_keys.sql} makes a milestone link and a release criterion refer to a milestone of their own
 *     project. The checks count the rows that already refer to a milestone of another project, which the new keys would refuse.
 * <li>{@code V36__milestone_order_and_criterion_keys.sql} makes the release criteria again without their copy of the milestone
 *     name: the milestone id becomes required and the code unique per milestone id. The checks count the criteria without a
 *     milestone of their own project, which the copy would refuse, and the criteria whose code is held twice by one milestone
 *     (possible only when the copies of the name had drifted apart), which the new key would refuse.
 * <li>{@code V56__test_case_catalog_v17.sql} replaces the milestone-bound test plan tables with project-owned test cases and
 *     N:M milestone links ({@code test_case_milestone}). Its pre-checks count blank {@code case_key} rows, test cases whose
 *     project does not exist, {@code test_plan_head}, {@code test_run}, and {@code test_case_waiver} rows referring to a
 *     milestone of another project, and published plan members, scope members, current case states, waivers, and aliases
 *     referring to a test case of another project (unpublished {@code HELD} or {@code STAGING} {@code test_plan_rev} rows are
 *     logged as a warning rather than reported as conflicts).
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

    private static final Logger LOG = LoggerFactory.getLogger(MigrationDataCheckRepository.class);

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
                """),
        CRITERION_MILESTONE_ID_MISSING("milestone_criterion.milestone_id_missing", """
                SELECT COUNT(*) FROM milestone_criterion c
                WHERE c.milestone_id IS NULL OR NOT EXISTS (
                  SELECT 1 FROM milestone m WHERE m.project_id = c.project_id AND m.id = c.milestone_id
                )
                """),
        CRITERION_CODE_IN_TWO_NAMES("milestone_criterion.code_in_two_names", """
                SELECT COUNT(*) FROM milestone_criterion c
                WHERE c.milestone_id IS NOT NULL AND EXISTS (
                  SELECT 1 FROM milestone_criterion o
                  WHERE o.project_id = c.project_id AND o.milestone_id = c.milestone_id AND o.code = c.code
                    AND o.id <> c.id
                )
                """),
        PROJECT_VERSION_ID_IN_TWO_PROJECTS("project_version.id_in_two_projects", """
                SELECT COUNT(*) FROM project_version pv
                WHERE pv.id IS NOT NULL AND EXISTS (
                  SELECT 1 FROM project_version o WHERE o.id = pv.id AND o.project_id <> pv.project_id
                )
                """),
        PROJECT_VERSION_ID_WITH_TWO_NAMES("project_version.id_with_two_names", """
                SELECT COUNT(*) FROM project_version pv
                WHERE pv.id IS NOT NULL AND EXISTS (
                  SELECT 1 FROM project_version o
                  WHERE o.project_id = pv.project_id AND o.id = pv.id AND o.name <> pv.name
                )
                """),
        PROJECT_VERSION_INCOMPLETE("project_version.incomplete", """
                SELECT COUNT(*) FROM project_version pv
                WHERE pv.project_id IS NULL OR pv.id IS NULL OR pv.name IS NULL
                   OR NOT EXISTS (SELECT 1 FROM project p WHERE p.id = pv.project_id)
                """),
        PROJECT_VERSION_DESCRIPTION_DROPPED("project_version.description_dropped", """
                SELECT COUNT(*) FROM project_version pv
                WHERE pv.description IS NOT NULL AND NOT EXISTS (
                  SELECT 1 FROM project_version k
                  WHERE k.project_id = pv.project_id AND k.name = pv.name AND k.description = pv.description
                    AND k.id = (
                      SELECT MIN(m.id) FROM project_version m
                      WHERE m.project_id = pv.project_id AND m.name = pv.name
                    )
                    AND NOT EXISTS (
                      SELECT 1 FROM project_version h
                      WHERE h.project_id = k.project_id AND h.name = k.name AND h.id = k.id
                        AND h.description > k.description
                    )
                )
                """),
        PROJECT_VERSION_ITEM_NOT_CARRIED("project_version_item.not_carried", """
                SELECT COUNT(*) FROM project_version_item pvi
                WHERE pvi.item_id IS NOT NULL AND pvi.version_id IS NOT NULL
                  AND NOT EXISTS (
                    SELECT 1 FROM project_version pv
                    WHERE pv.project_id = pvi.project_id AND pv.id = pvi.version_id AND pv.name IS NOT NULL
                      AND pvi.item_kind IN ('issue', 'spec', 'task')
                  )
                  AND NOT EXISTS (
                    SELECT 1 FROM project_version pv
                    JOIN milestone_criterion c ON c.project_id = pv.project_id AND c.milestone_name = pv.name
                    WHERE pv.project_id = pvi.project_id AND pv.id = pvi.version_id AND c.id = pvi.item_id
                      AND pvi.item_kind = 'criterion'
                  )
                """),
        MILESTONE_ARCHIVE_UNKNOWN_PROJECT("milestone_archive.unknown_project", """
                SELECT COUNT(*) FROM milestone_archive ma
                WHERE NOT EXISTS (SELECT 1 FROM project p WHERE p.id = ma.project_id)
                """),
        MILESTONE_ITEM_OTHER_PROJECT("milestone_item.other_project", """
                SELECT COUNT(*) FROM milestone_item mi
                WHERE NOT EXISTS (
                  SELECT 1 FROM milestone m WHERE m.project_id = mi.project_id AND m.id = mi.milestone_id
                )
                """),
        MILESTONE_CRITERION_OTHER_PROJECT("milestone_criterion.other_project", """
                SELECT COUNT(*) FROM milestone_criterion c
                WHERE c.milestone_id IS NOT NULL AND NOT EXISTS (
                  SELECT 1 FROM milestone m WHERE m.project_id = c.project_id AND m.id = c.milestone_id
                )
                """),
        TEST_CASE_BLANK_KEY("test_case.blank_key", """
                SELECT COUNT(*) FROM test_case tc
                WHERE TRIM(tc.case_key) = ''
                """),
        TEST_CASE_UNKNOWN_PROJECT("test_case.unknown_project", """
                SELECT COUNT(*) FROM test_case tc
                WHERE NOT EXISTS (SELECT 1 FROM project p WHERE p.id = tc.project_id)
                """),
        TEST_PLAN_HEAD_OTHER_PROJECT("test_plan_head.other_project", """
                SELECT COUNT(*) FROM test_plan_head h
                WHERE NOT EXISTS (
                  SELECT 1 FROM milestone m WHERE m.project_id = h.project_id AND m.id = h.milestone_id
                )
                """),
        TEST_RUN_OTHER_PROJECT("test_run.other_project", """
                SELECT COUNT(*) FROM test_run r
                WHERE NOT EXISTS (
                  SELECT 1 FROM milestone m WHERE m.project_id = r.project_id AND m.id = r.milestone_id
                )
                """),
        TEST_CASE_WAIVER_OTHER_PROJECT("test_case_waiver.other_project", """
                SELECT COUNT(*) FROM test_case_waiver w
                WHERE NOT EXISTS (
                  SELECT 1 FROM milestone m WHERE m.project_id = w.project_id AND m.id = w.milestone_id
                )
                """),
        TEST_PLAN_MEMBER_CASE_OTHER_PROJECT("test_plan_member.case_other_project", """
                SELECT COUNT(*) FROM test_plan_head h
                JOIN test_plan_member m ON m.rev_id = h.head_rev_id
                WHERE h.head_rev_id IS NOT NULL
                  AND NOT EXISTS (
                    SELECT 1 FROM test_case tc WHERE tc.project_id = h.project_id AND tc.id = m.case_id
                  )
                """),
        TEST_SCOPE_MEMBER_CASE_OTHER_PROJECT("test_scope_member.case_other_project", """
                SELECT COUNT(*) FROM test_scope_member sm
                JOIN test_plan_head h ON h.project_id = sm.project_id AND h.milestone_id = sm.milestone_id
                WHERE h.head_rev_id IS NOT NULL AND sm.rev_id = h.head_rev_id
                  AND EXISTS (
                    SELECT 1 FROM test_plan_member m WHERE m.rev_id = h.head_rev_id AND m.case_id = sm.case_id
                  )
                  AND NOT EXISTS (
                    SELECT 1 FROM test_case tc WHERE tc.project_id = sm.project_id AND tc.id = sm.case_id
                  )
                """),
        TEST_CASE_STATE_CASE_OTHER_PROJECT("test_case_state.case_other_project", """
                SELECT COUNT(*) FROM test_case_state s
                JOIN test_plan_head h ON h.project_id = s.project_id AND h.milestone_id = s.milestone_id
                WHERE h.head_rev_id IS NOT NULL AND s.plan_rev_id = h.head_rev_id
                  AND s.publish_seq > h.head_seq
                  AND EXISTS (
                    SELECT 1 FROM test_plan_member m WHERE m.rev_id = h.head_rev_id AND m.case_id = s.case_id
                  )
                  AND NOT EXISTS (
                    SELECT 1 FROM test_case tc WHERE tc.project_id = s.project_id AND tc.id = s.case_id
                  )
                """),
        TEST_CASE_WAIVER_CASE_OTHER_PROJECT("test_case_waiver.case_other_project", """
                SELECT COUNT(*) FROM test_case_waiver w
                WHERE NOT EXISTS (
                  SELECT 1 FROM test_case tc WHERE tc.project_id = w.project_id AND tc.id = w.case_id
                )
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
            "V32__unify_milestones.sql", List.of(SqlBuilder.LockTable.MILESTONE_ARCHIVE,
                    SqlBuilder.LockTable.MILESTONE_CRITERION, SqlBuilder.LockTable.PROJECT,
                    SqlBuilder.LockTable.PROJECT_VERSION, SqlBuilder.LockTable.PROJECT_VERSION_ITEM),
            "V33__milestone_project_keys.sql", List.of(SqlBuilder.LockTable.MILESTONE,
                    SqlBuilder.LockTable.MILESTONE_CRITERION, SqlBuilder.LockTable.MILESTONE_ITEM),
            "V36__milestone_order_and_criterion_keys.sql", List.of(SqlBuilder.LockTable.MILESTONE,
                    SqlBuilder.LockTable.MILESTONE_CRITERION),
            "V56__test_case_catalog_v17.sql", List.of(SqlBuilder.LockTable.MILESTONE,
                    SqlBuilder.LockTable.PROJECT, SqlBuilder.LockTable.TEST_CASE,
                    SqlBuilder.LockTable.TEST_CASE_STATE, SqlBuilder.LockTable.TEST_CASE_ALIAS,
                    SqlBuilder.LockTable.TEST_CASE_WAIVER, SqlBuilder.LockTable.TEST_PLAN_HEAD,
                    SqlBuilder.LockTable.TEST_PLAN_MEMBER, SqlBuilder.LockTable.TEST_PLAN_REV,
                    SqlBuilder.LockTable.TEST_RUN, SqlBuilder.LockTable.TEST_SCOPE_MEMBER),
            "V59__test_case_alias_project_keys.sql", List.of(SqlBuilder.LockTable.TEST_CASE,
                    SqlBuilder.LockTable.TEST_CASE_ALIAS));

    private static final Map<String, List<Check>> CHECKS = Map.of(
            "V59__test_case_alias_project_keys.sql", List.of(
                    Check.ALIAS_OTHER_PROJECT,
                    Check.TEST_CASE_BLANK_TEXT),
            "V36__milestone_order_and_criterion_keys.sql", List.of(
                    Check.CRITERION_MILESTONE_ID_MISSING,
                    Check.CRITERION_CODE_IN_TWO_NAMES),
            "V32__unify_milestones.sql", List.of(
                    Check.PROJECT_VERSION_ID_IN_TWO_PROJECTS,
                    Check.PROJECT_VERSION_ID_WITH_TWO_NAMES,
                    Check.PROJECT_VERSION_INCOMPLETE,
                    Check.PROJECT_VERSION_DESCRIPTION_DROPPED,
                    Check.PROJECT_VERSION_ITEM_NOT_CARRIED,
                    Check.MILESTONE_ARCHIVE_UNKNOWN_PROJECT),
            "V33__milestone_project_keys.sql", List.of(
                    Check.MILESTONE_ITEM_OTHER_PROJECT,
                    Check.MILESTONE_CRITERION_OTHER_PROJECT),
            "V56__test_case_catalog_v17.sql", List.of(
                    Check.TEST_CASE_BLANK_KEY,
                    Check.TEST_CASE_UNKNOWN_PROJECT,
                    Check.TEST_PLAN_HEAD_OTHER_PROJECT,
                    Check.TEST_RUN_OTHER_PROJECT,
                    Check.TEST_CASE_WAIVER_OTHER_PROJECT,
                    Check.TEST_PLAN_MEMBER_CASE_OTHER_PROJECT,
                    Check.TEST_SCOPE_MEMBER_CASE_OTHER_PROJECT,
                    Check.TEST_CASE_STATE_CASE_OTHER_PROJECT,
                    Check.TEST_CASE_WAIVER_CASE_OTHER_PROJECT,
                    Check.ALIAS_OTHER_PROJECT));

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
        if ("V56__test_case_catalog_v17.sql".equals(fileName)) {
            // every revision that was never published (held for a decision, or still being staged: ck_tpr_state of V44)
            long undecided = jdbc.sql("SELECT COUNT(*) FROM test_plan_rev WHERE state IN ('HELD', 'STAGING')")
                    .query(Long.class).single();
            if (undecided > 0) {
                LOG.warn("{}: {} unpublished (HELD or STAGING) pre-v17 test_plan_rev row(s) will be discarded when V56 drops test_plan_* tables (only published head links are migrated; see docs/compatibility.md)",
                        fileName, undecided);
            }
        }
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
