// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;

/**
 * The test scopes of the issues and tasks: the selectors that an author writes and the membership that they give among the
 * enabled test cases of the project that are linked to the milestone of their owner. A selector is written once and deleted
 * when the author takes it away; the membership of an owner is replaced whole each time it is counted again. Like every
 * repository it joins the transaction of its caller and opens none; the callers hold the row of the project.
 */
@Repository
@Validated
public class TestScopeRepository {

    /** One selector of a scope. */
    public record Selector(String projectId, String ownerEntity, String ownerId, @Positive int selectorNo, String milestoneId,
            TestSelectorMode mode, TestPatternKind kind, String pattern, String createdBy, Instant createdAt) {
    }

    /** An owner of a scope: an issue or a task, by the token of its entity in upper case. */
    public record Owner(String entity, String id) {
    }

    private static final String SELECTOR_COLUMNS = "project_id, owner_entity, owner_id, selector_no, milestone_id, sel_mode, "
            + "pattern_kind, pattern, created_by, created_at";

    private static final int BATCH = 1000;

    private static final List<String> MEMBER_COLUMNS = List.of("owner_entity", "owner_id", "case_id", "project_id",
            "milestone_id");

    /** The primary key of {@code test_scope_member}, its only unique key. */
    private static final List<String> MEMBER_KEY = List.of("owner_entity", "owner_id", "case_id");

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
                .param("entity", owner.entity()).param("id", owner.id()).query((rs, _) -> selectorRow(rs)).list();
    }

    /** The selectors of the owners in a milestone, by owner, each list in the order of the number. */
    public Map<Owner, List<Selector>> selectorsOfMilestone(String project, String milestone) {
        Map<Owner, List<Selector>> out = new LinkedHashMap<>();
        jdbc.sql("SELECT " + SELECTOR_COLUMNS + " FROM test_selector WHERE project_id = :project AND milestone_id = :milestone "
                + "ORDER BY owner_entity, owner_id, selector_no")
                .param("project", project).param("milestone", milestone).query((rs, _) -> selectorRow(rs)).list()
                .forEach(s -> out.computeIfAbsent(new Owner(s.ownerEntity(), s.ownerId()), _ -> new ArrayList<>()).add(s));
        return out;
    }

    /** The number the next selector of an owner takes: one more than the highest it has had and still has. */
    public int nextSelectorNo(Owner owner) {
        Integer max = jdbc.sql("SELECT MAX(selector_no) FROM test_selector WHERE owner_entity = :entity AND owner_id = :id")
                .param("entity", owner.entity()).param("id", owner.id()).query(Integer.class).optional().orElse(0);
        return max + 1;
    }

    /** The selectors of a project that name one of the cases by its number, in the order of the owner and of their number. */
    public List<Selector> selectorsOfCases(String project, Collection<String> caseIds) {
        return InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT " + SELECTOR_COLUMNS + " FROM test_selector "
                + "WHERE project_id = :project AND pattern_kind = :kind AND pattern IN (:ids) "
                + "ORDER BY owner_entity, owner_id, selector_no")
                .param("project", project).param("kind", TestPatternKind.CASE.name()).param("ids", chunk)
                .query((rs, _) -> selectorRow(rs)).list());
    }

    public void insertSelector(@Valid Selector s) {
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
                .param("entity", owner.entity()).param("id", owner.id()).query((rs, _) -> rs.getString(1)).list());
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
                .param("row_count", limit).query((rs, _) -> rs.getString(1)).list();
    }

    /** Issues and tasks whose current test scope includes {@code caseId}, ordered by entity and id. */
    public List<Owner> ownersOfCase(String project, String caseId, int limit) {
        return jdbc.sql(sqlBuilder.applyLimit("SELECT DISTINCT owner_entity, owner_id FROM test_scope_member "
                + "WHERE project_id = :project AND case_id = :case ORDER BY owner_entity, owner_id", ":row_count"))
                .param("project", project).param("case", caseId).param("row_count", limit)
                .query((rs, _) -> new Owner(rs.getString(1), rs.getString(2))).list();
    }

    /** The cases of the scopes of the owners in a milestone, by owner. */
    public Map<Owner, Set<String>> membersOfMilestone(String milestone) {
        Map<Owner, Set<String>> out = new LinkedHashMap<>();
        jdbc.sql("SELECT owner_entity, owner_id, case_id FROM test_scope_member WHERE milestone_id = :milestone "
                + "ORDER BY owner_entity, owner_id, case_id")
                .param("milestone", milestone)
                .query((rs, _) -> Map.entry(new Owner(rs.getString(1), rs.getString(2)), rs.getString(3))).list()
                .forEach(e -> out.computeIfAbsent(e.getKey(), _ -> new LinkedHashSet<>()).add(e.getValue()));
        return out;
    }

    /** Issues and tasks in a milestone whose current test scope includes {@code caseId}, ordered by entity and id. */
    public List<Owner> ownersOfCaseInMilestone(String project, String milestone, String caseId) {
        return jdbc.sql("SELECT DISTINCT owner_entity, owner_id FROM test_scope_member "
                + "WHERE project_id = :project AND milestone_id = :milestone AND case_id = :case "
                + "ORDER BY owner_entity, owner_id")
                .param("project", project).param("milestone", milestone).param("case", caseId)
                .query((rs, _) -> new Owner(rs.getString(1), rs.getString(2))).list();
    }

    /** Those of the cases that are in the scope of an owner. */
    public Set<String> membersAmong(Owner owner, Collection<String> caseIds) {
        return new LinkedHashSet<>(InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT case_id FROM test_scope_member "
                + "WHERE owner_entity = :entity AND owner_id = :id AND case_id IN (:ids) ORDER BY case_id")
                .param("entity", owner.entity()).param("id", owner.id()).param("ids", chunk)
                .query((rs, _) -> rs.getString(1)).list()));
    }

    /** Replaces the membership of an owner with {@code caseIds} in the milestone. Only the rows that differ are written. */
    public void replaceMembers(Owner owner, String project, String milestone, Collection<String> caseIds) {
        jdbc.sql("DELETE FROM test_scope_member WHERE owner_entity = :entity AND owner_id = :id "
                + "AND milestone_id <> :milestone")
                .param("entity", owner.entity()).param("id", owner.id()).param("milestone", milestone).update();
        Set<String> wanted = new LinkedHashSet<>(caseIds);
        Set<String> present = members(owner);
        changeMembers(owner, project, milestone, wanted.stream().filter(caseId -> !present.contains(caseId)).toList(),
                present.stream().filter(caseId -> !wanted.contains(caseId)).toList());
    }

    /** Puts cases that are not in the scope of an owner into it, and takes others out. */
    public void changeMembers(Owner owner, String project, String milestone, List<String> gained, List<String> lost) {
        batchJdbc.batchUpdate("DELETE FROM test_scope_member WHERE owner_entity = ? AND owner_id = ? AND case_id = ?",
                lost, BATCH, (ps, caseId) -> {
                    ps.setString(1, owner.entity());
                    ps.setString(2, owner.id());
                    ps.setString(3, caseId);
                });
        batchJdbc.batchUpdate("INSERT INTO test_scope_member (owner_entity, owner_id, case_id, project_id, milestone_id) "
                + "VALUES (?, ?, ?, ?, ?)", gained, BATCH, (ps, caseId) -> {
                    ps.setString(1, owner.entity());
                    ps.setString(2, owner.id());
                    ps.setString(3, caseId);
                    ps.setString(4, project);
                    ps.setString(5, milestone);
                });
    }

    /** Adds a single case to an owner's scope membership if not already present. */
    public void addMember(Owner owner, String project, String milestone, String caseId) {
        sqlBuilder.generateInsertUnlessKey("test_scope_member", MEMBER_COLUMNS, MEMBER_KEY).insert(jdbc, statement -> statement
                .param("owner_entity", owner.entity()).param("owner_id", owner.id()).param("case_id", caseId)
                .param("project_id", project).param("milestone_id", milestone));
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

    private static Selector selectorRow(ResultSet rs) throws SQLException {
        return new Selector(rs.getString("project_id"), rs.getString("owner_entity"), rs.getString("owner_id"),
                rs.getInt("selector_no"), rs.getString("milestone_id"), TestSelectorMode.valueOf(rs.getString("sel_mode")),
                TestPatternKind.valueOf(rs.getString("pattern_kind")), rs.getString("pattern"), rs.getString("created_by"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")));
    }
}
