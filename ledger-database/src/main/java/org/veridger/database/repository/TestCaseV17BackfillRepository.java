// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.repository.TestCaseRepository.Case;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestPatternKind;

/**
 * Owner-DDL Stage 2 migration repository used exclusively by {@code ledger-cli migrate} after {@code V56} to renumber
 * pre-v17 6-digit test case ids ({@code id = prior_id}) to {@code <PROJECT_CODE>-TC-<KIND_CODE>-<NNNN>}: it inserts the new
 * row, repoints every child row and deletes the old one, so no key of the schema needs {@code ON UPDATE CASCADE}. Every link of
 * a case is keyed by its project (an alias as well, from {@code V59}), so the rows it repoints are those of one project.
 */
@Repository
public class TestCaseV17BackfillRepository {

    /** Project needing Stage 2 v17 test case renumbering. */
    public record ProjectRef(String id, String code) {
    }

    private static final long TEMP_NO_OFFSET = 1_000_000_000L;
    private static final String MIGRATING_PREFIX = "migrating:";

    private static final List<String> SEQ_COLUMNS = List.of("project_id", "kind_code", "next_no");

    /** The primary key of {@code test_case_seq}, its only unique key. */
    private static final List<String> SEQ_KEY = List.of("project_id", "kind_code");

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public TestCaseV17BackfillRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /** Projects that still contain pre-v17 test case rows where {@code id = prior_id}. */
    public List<ProjectRef> projectsNeedingBackfill() {
        return jdbc.sql("SELECT DISTINCT p.id, p.code FROM test_case tc JOIN project p ON p.id = tc.project_id "
                + "WHERE tc.prior_id IS NOT NULL AND tc.id = tc.prior_id ORDER BY p.id")
                .query((rs, _) -> new ProjectRef(rs.getString(1), rs.getString(2))).list();
    }

    /** Pre-v17 rows of a project still carrying their 6-digit id, in original {@code case_no} order. */
    public List<Case> unmigratedCases(String projectId) {
        return jdbc.sql("SELECT " + TestCaseRepository.CASE_COLUMNS + " FROM test_case "
                + "WHERE project_id = :project AND prior_id IS NOT NULL AND id = prior_id ORDER BY case_no")
                .param("project", projectId).query((rs, _) -> TestCaseRepository.caseRow(rs)).list();
    }

    /** Highest {@code kind_seq} already occupied by migrated or newly created rows per kind in a project. */
    public Map<String, Long> maxMigratedKindSeqs(String projectId) {
        Map<String, Long> out = new HashMap<>();
        jdbc.sql("SELECT kind_code, MAX(kind_seq) FROM test_case WHERE project_id = :project "
                + "AND (prior_id IS NULL OR id <> prior_id) GROUP BY kind_code")
                .param("project", projectId)
                .query((rs, _) -> Map.entry(rs.getString(1), rs.getLong(2))).list()
                .forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    /**
     * Atomically replaces one pre-v17 test case primary key with its canonical v17 id inside the caller's project
     * transaction: frees unique slots on the old row, inserts the new row, repoints the rows that name the old id (the child
     * tables that a case of an earlier release can have, and the selectors by case number that V61 made of its scopes), and
     * deletes the old row.
     */
    public void renumberCase(Case oldRow, String newId, String newKindCode, long newKindSeq, String newTitle,
            String newPurpose) {
        String oldId = oldRow.id();
        String projectId = oldRow.projectId();

        // 1. Move unique columns on the old row out of the way so the new row can claim them without collision.
        jdbc.sql("UPDATE test_case SET case_no = :tmpCaseNo, kind_seq = :tmpKindSeq, test_ref_key = :tmpRefKey "
                + "WHERE id = :oldId AND project_id = :project")
                .param("tmpCaseNo", oldRow.caseNo() + TEMP_NO_OFFSET)
                .param("tmpKindSeq", oldRow.kindSeq() + TEMP_NO_OFFSET)
                .param("tmpRefKey", MIGRATING_PREFIX + oldId)
                .param("oldId", oldId)
                .param("project", projectId)
                .update();

        // 2. Insert the canonical v17 row holding the original case_no, test_ref_key, and prior_id = oldId.
        TestCasePriority priority = oldRow.priority();
        jdbc.sql("INSERT INTO test_case (" + TestCaseRepository.CASE_COLUMNS + ") VALUES ("
                + ":id, :project, :kind, :kindSeq, :caseNo, :title, :purpose, :preconditions, :inputs, :steps, "
                + ":expectedResult, :postconditions, :environment, :priority, :testRef, :testRefHash, :testRefKey, "
                + ":framework, :sourcePath, :tags, :priorId, :state, :version, :createdBy, :createdAt, :updatedBy, "
                + ":updatedAt)")
                .param("id", newId)
                .param("project", projectId)
                .param("kind", newKindCode)
                .param("kindSeq", newKindSeq)
                .param("caseNo", oldRow.caseNo())
                .param("title", newTitle)
                .param("purpose", newPurpose)
                .param("preconditions", oldRow.preconditions(), Types.VARCHAR)
                .param("inputs", oldRow.inputs(), Types.VARCHAR)
                .param("steps", oldRow.steps(), Types.VARCHAR)
                .param("expectedResult", oldRow.expectedResult(), Types.VARCHAR)
                .param("postconditions", oldRow.postconditions(), Types.VARCHAR)
                .param("environment", oldRow.environment(), Types.VARCHAR)
                .param("priority", priority == null ? null : priority.token(), Types.VARCHAR)
                .param("testRef", oldRow.testRef(), Types.VARCHAR)
                .param("testRefHash", oldRow.testRefHash(), Types.VARCHAR)
                .param("testRefKey", oldRow.testRefKey())
                .param("framework", oldRow.framework(), Types.VARCHAR)
                .param("sourcePath", oldRow.sourcePath(), Types.VARCHAR)
                .param("tags", oldRow.tags(), Types.VARCHAR)
                .param("priorId", oldId)
                .param("state", oldRow.state().token())
                .param("version", oldRow.version())
                .param("createdBy", oldRow.createdBy())
                .param("createdAt", UtcTime.toDb(oldRow.createdAt()))
                .param("updatedBy", oldRow.updatedBy())
                .param("updatedAt", UtcTime.toDb(oldRow.updatedAt()))
                .update();

        // 3. Repoint every child table referencing test_case(id) or test_case(project_id, id).
        jdbc.sql("UPDATE test_case_milestone SET case_id = :newId WHERE project_id = :project AND case_id = :oldId")
                .param("newId", newId).param("project", projectId).param("oldId", oldId).update();
        jdbc.sql("UPDATE test_result SET case_id = :newId WHERE case_id = :oldId")
                .param("newId", newId).param("oldId", oldId).update();
        jdbc.sql("UPDATE test_case_state SET case_id = :newId WHERE project_id = :project AND case_id = :oldId")
                .param("newId", newId).param("project", projectId).param("oldId", oldId).update();
        jdbc.sql("UPDATE test_case_waiver SET case_id = :newId WHERE project_id = :project AND case_id = :oldId")
                .param("newId", newId).param("project", projectId).param("oldId", oldId).update();
        jdbc.sql("UPDATE test_scope_member SET case_id = :newId WHERE project_id = :project AND case_id = :oldId")
                .param("newId", newId).param("project", projectId).param("oldId", oldId).update();
        jdbc.sql("UPDATE test_selector SET pattern = :newId WHERE project_id = :project AND pattern_kind = :byNumber "
                + "AND pattern = :oldId").param("newId", newId).param("project", projectId)
                .param("byNumber", TestPatternKind.CASE.name()).param("oldId", oldId).update();
        jdbc.sql("UPDATE test_case_spec SET case_id = :newId WHERE project_id = :project AND case_id = :oldId")
                .param("newId", newId).param("project", projectId).param("oldId", oldId).update();
        jdbc.sql("UPDATE test_case_alias SET old_case_id = :newId WHERE project_id = :project AND old_case_id = :oldId")
                .param("newId", newId).param("project", projectId).param("oldId", oldId).update();
        jdbc.sql("UPDATE test_case_alias SET new_case_id = :newId WHERE project_id = :project AND new_case_id = :oldId")
                .param("newId", newId).param("project", projectId).param("oldId", oldId).update();

        // 4. Delete the superseded pre-v17 row now that no child row references it.
        jdbc.sql("DELETE FROM test_case WHERE id = :oldId AND project_id = :project")
                .param("oldId", oldId).param("project", projectId).update();
    }

    /** Synchronizes {@code test_case_seq} for a project after renumbering. */
    public void syncKindSeq(String projectId, String kindCode, long nextNo) {
        jdbc.sql(sqlBuilder.generateUpsert("test_case_seq", SEQ_COLUMNS, SEQ_KEY, List.of("next_no")))
                .param("project_id", projectId).param("kind_code", kindCode).param("next_no", nextNo).update();
    }
}
