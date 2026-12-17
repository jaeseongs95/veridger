// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The test scopes of the issues and tasks: the selectors that an author writes and the membership that they give against the
 * head revision of the plan of the milestone of their owner. A selector is written once and deleted when the author takes it
 * away; the membership of an owner is replaced whole each time it is counted again. Like every repository it joins the
 * transaction of its caller and opens none; the callers hold the row of the project.
 */
@Repository
public class TestScopeRepository {

    /** One selector of a scope. */
    public record Selector(String projectId, String ownerEntity, String ownerId, int selectorNo, String milestoneId,
            TestSelectorMode mode, TestPatternKind kind, String pattern, String createdBy, Instant createdAt) {
    }

    /** An owner of a scope: an issue or a task, by the token of its entity in upper case. */
    public record Owner(String entity, String id) {
    }

    private static final String SELECTOR_COLUMNS = "project_id, owner_entity, owner_id, selector_no, milestone_id, sel_mode, "
            + "pattern_kind, pattern, created_by, created_at";

    private static final int BATCH = 1000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final SqlBuilder sqlBuilder;

    public TestScopeRepository(JdbcClient jdbc, JdbcTemplate batchJdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
        this.sqlBuilder = sqlBuilder;
    }

    // ---- selectors

    /** The selectors of an owner in the order of their number. */
    public List<Selector> selectors(Owner owner) {
        return jdbc.sql("SELECT " + SELECTOR_COLUMNS + " FROM test_selector WHERE owner_entity = :entity AND owner_id = :id "
                + "ORDER BY selector_no")
                .param("entity", owner.entity()).param("id", owner.id()).query(TestScopeRepository::selectorRow).list();
    }

    /** The selectors of the owners in a milestone, by owner, each list in the order of the number. */
    public Map<Owner, List<Selector>> selectorsOfMilestone(String project, String milestone) {
        Map<Owner, List<Selector>> out = new LinkedHashMap<>();
        jdbc.sql("SELECT " + SELECTOR_COLUMNS + " FROM test_selector WHERE project_id = :project AND milestone_id = :milestone "
                + "ORDER BY owner_entity, owner_id, selector_no")
                .param("project", project).param("milestone", milestone).query(TestScopeRepository::selectorRow).list()
                .forEach(s -> out.computeIfAbsent(new Owner(s.ownerEntity(), s.ownerId()), k -> new ArrayList<>()).add(s));
        return out;
    }

    /** The number the next selector of an owner takes: one more than the highest it has had and still has. */
    public int nextSelectorNo(Owner owner) {
        Integer max = jdbc.sql("SELECT MAX(selector_no) FROM test_selector WHERE owner_entity = :entity AND owner_id = :id")
                .param("entity", owner.entity()).param("id", owner.id()).query(Integer.class).optional().orElse(0);
        return max + 1;
    }

    public void insertSelector(Selector s) {
        jdbc.sql("INSERT INTO test_selector (" + SELECTOR_COLUMNS + ") VALUES (:project, :entity, :owner, :no, :milestone, "
                + ":mode, :kind, :pattern, :by, :at)")
                .param("project", s.projectId()).param("entity", s.ownerEntity()).param("owner", s.ownerId())
                .param("no", s.selectorNo()).param("milestone", s.milestoneId()).param("mode", s.mode().name())
                .param("kind", s.kind().name()).param("pattern", s.pattern()).param("by", s.createdBy())
                .param("at", UtcTime.toDb(s.createdAt())).update();
    }

    /** Deletes one selector of an owner; whether there was one. */
    public boolean deleteSelector(Owner owner, int selectorNo) {
        return jdbc.sql("DELETE FROM test_selector WHERE owner_entity = :entity AND owner_id = :id AND selector_no = :no")
                .param("entity", owner.entity()).param("id", owner.id()).param("no", selectorNo).update() == 1;
    }

    // ---- membership

    /** The cases of the scope of an owner, in the order of their id. */
    public Set<String> members(Owner owner) {
        return new LinkedHashSet<>(jdbc.sql("SELECT case_id FROM test_scope_member WHERE owner_entity = :entity "
                + "AND owner_id = :id ORDER BY case_id")
                .param("entity", owner.entity()).param("id", owner.id()).query(String.class).list());
    }

    /** How many cases are in the scope of an owner. */
    public int memberCount(Owner owner) {
        return jdbc.sql("SELECT COUNT(*) FROM test_scope_member WHERE owner_entity = :entity AND owner_id = :id")
                .param("entity", owner.entity()).param("id", owner.id()).query(Integer.class).single();
    }

    /** Keyset page of case ids in the scope of an owner after {@code afterCaseId}, at most {@code limit}. */
    public List<String> memberPage(Owner owner, String afterCaseId, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT case_id FROM test_scope_member WHERE owner_entity = :entity "
                + "AND owner_id = :id AND case_id > :after ORDER BY case_id", ":row_count"))
                .param("entity", owner.entity()).param("id", owner.id()).param("after", afterCaseId)
                .param("row_count", limit).query(String.class).list();
    }

    /** Issues and tasks whose current test scope includes {@code caseId}, ordered by entity and id. */
    public List<Owner> ownersOfCase(String project, String caseId, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT DISTINCT owner_entity, owner_id FROM test_scope_member "
                + "WHERE project_id = :project AND case_id = :case ORDER BY owner_entity, owner_id", ":row_count"))
                .param("project", project).param("case", caseId).param("row_count", limit)
                .query((rs, n) -> new Owner(rs.getString(1), rs.getString(2))).list();
    }

    /** The cases of the scopes of the owners in a milestone, by owner. */
    public Map<Owner, Set<String>> membersOfMilestone(String milestone) {
        Map<Owner, Set<String>> out = new LinkedHashMap<>();
        jdbc.sql("SELECT owner_entity, owner_id, case_id FROM test_scope_member WHERE milestone_id = :milestone "
                + "ORDER BY owner_entity, owner_id, case_id")
                .param("milestone", milestone)
                .query((rs, n) -> Map.entry(new Owner(rs.getString(1), rs.getString(2)), rs.getString(3))).list()
                .forEach(e -> out.computeIfAbsent(e.getKey(), k -> new LinkedHashSet<>()).add(e.getValue()));
        return out;
    }

    /** Issues and tasks in a milestone whose current test scope includes {@code caseId}, ordered by entity and id. */
    public List<Owner> ownersOfCaseInMilestone(String project, String milestone, String caseId) {
        return jdbc.sql("SELECT DISTINCT owner_entity, owner_id FROM test_scope_member "
                + "WHERE project_id = :project AND milestone_id = :milestone AND case_id = :case "
                + "ORDER BY owner_entity, owner_id")
                .param("project", project).param("milestone", milestone).param("case", caseId)
                .query((rs, n) -> new Owner(rs.getString(1), rs.getString(2))).list();
    }

    /** Replaces the membership of an owner with {@code caseIds} in the milestone. */
    public void replaceMembers(Owner owner, String project, String milestone, Collection<String> caseIds) {
        jdbc.sql("DELETE FROM test_scope_member WHERE owner_entity = :entity AND owner_id = :id")
                .param("entity", owner.entity()).param("id", owner.id()).update();
        if (caseIds.isEmpty()) {
            return;
        }
        batchJdbc.batchUpdate("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                + "VALUES (?, ?, ?, ?, ?)", List.copyOf(caseIds), BATCH, (ps, caseId) -> {
                    ps.setString(1, owner.entity());
                    ps.setString(2, owner.id());
                    ps.setString(3, caseId);
                    ps.setString(4, project);
                    ps.setString(5, milestone);
                });
    }

    /** Adds a single case to an owner's scope membership if not already present. */
    public void addMember(Owner owner, String project, String milestone, String caseId) {
        Integer seen = jdbc.sql("SELECT COUNT(*) FROM test_scope_member WHERE owner_entity = :entity "
                + "AND owner_id = :id AND case_id = :case")
                .param("entity", owner.entity()).param("id", owner.id()).param("case", caseId)
                .query(Integer.class).single();
        if (seen == 0) {
            jdbc.sql("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                    + "VALUES (:entity, :id, :case, :project, :milestone)")
                    .param("entity", owner.entity()).param("id", owner.id()).param("case", caseId)
                    .param("project", project).param("milestone", milestone).update();
        }
    }

    /** Removes a single case from an owner's scope membership. */
    public void removeMember(Owner owner, String caseId) {
        jdbc.sql("DELETE FROM test_scope_member WHERE owner_entity = :entity AND owner_id = :id AND case_id = :case")
                .param("entity", owner.entity()).param("id", owner.id()).param("case", caseId).update();
    }

    /** Removes a case from all scope memberships in a milestone. */
    public void removeCaseFromMilestone(String project, String milestone, String caseId) {
        jdbc.sql("DELETE FROM test_scope_member WHERE project_id = :project AND milestone_id = :milestone "
                + "AND case_id = :case")
                .param("project", project).param("milestone", milestone).param("case", caseId).update();
    }

    /** Removes a case from all scope memberships across a project. */
    public void removeCaseFromProject(String project, String caseId) {
        jdbc.sql("DELETE FROM test_scope_member WHERE project_id = :project AND case_id = :case")
                .param("project", project).param("case", caseId).update();
    }

    private static Selector selectorRow(ResultSet rs, int n) throws SQLException {
        return new Selector(rs.getString("project_id"), rs.getString("owner_entity"), rs.getString("owner_id"),
                rs.getInt("selector_no"), rs.getString("milestone_id"), TestSelectorMode.valueOf(rs.getString("sel_mode")),
                TestPatternKind.valueOf(rs.getString("pattern_kind")), rs.getString("pattern"), rs.getString("created_by"),
                UtcTime.read(rs, "created_at"));
    }
}
