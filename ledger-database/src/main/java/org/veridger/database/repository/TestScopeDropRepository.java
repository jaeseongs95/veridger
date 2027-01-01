// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.TestCaseState;

/**
 * The test cases that were taken out before they were met: out of the test scope of an issue or a task, or out of a milestone,
 * whose owner is then the milestone itself. A row names the history row of the change, which tells who did it, when and why. Like
 * every repository it joins the transaction of its caller and opens none; the callers hold the row of the project.
 */
@Repository
@RequiredArgsConstructor
public class TestScopeDropRepository {

    /** One case that one owner lost before it was met. */
    public record Drop(Owner owner, String caseId, String title, String droppedBy, Instant droppedAt, String reason) {
    }

    /** The project and the case of a drop of a milestone, as far as forgetting it needs them. */
    private record Dropped(String projectId, String caseId) {
    }

    /** An issue or a task that has a case again, and the case. */
    private record Back(Owner owner, String caseId) {
    }

    /** Where a drop is recorded: the owner that lost the case, the milestone and the number of the case. */
    public record Lost(Owner owner, String milestoneId, String caseId) {
    }

    /** A drop to record: where it is and the history row of the change that took the case. */
    public record Taken(Lost where, long historyId) {
    }

    private static final int BATCH = 1000;

    /** The drops of a milestone itself. */
    private static final String DROPPED = "SELECT project_id, case_id FROM test_scope_drop "
            + "WHERE milestone_id = :milestone AND owner_entity = :ofMilestone";

    /**
     * The issues and tasks whose scope holds a case in the milestone that they lost before, in whatever milestone. The members
     * are found by their milestone and the drops by their owner, so both are read by an index.
     */
    private static final String BACK = "SELECT DISTINCT d.owner_entity, d.owner_id, d.case_id FROM test_scope_member m "
            + "JOIN test_scope_drop d ON d.owner_entity = m.owner_entity AND d.owner_id = m.owner_id AND d.case_id = m.case_id "
            + "WHERE m.milestone_id = :milestone";

    private static final String DROPS = "SELECT d.owner_entity, d.owner_id, d.case_id, c.title, h.author_id, h.occurred_at, "
            + "h.reason FROM test_scope_drop d "
            + "JOIN test_case c ON c.project_id = d.project_id AND c.id = d.case_id "
            + "JOIN history h ON h.id = d.history_id ";

    /**
     * Of a drop {@code d}: its owner does not have the case again, in whatever milestone. A row of a case that the owner has
     * again can remain, and every read that shows what was taken out leaves it out. A milestone never has members.
     */
    private static final String NOT_HELD_AGAIN = "NOT EXISTS (SELECT 1 FROM test_scope_member m "
            + "WHERE m.owner_entity = d.owner_entity AND m.owner_id = d.owner_id AND m.case_id = d.case_id) ";

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final SqlBuilder sqlBuilder;

    /** Records that the change of {@code historyId} took the cases from the owner, in place of an earlier change that did. */
    public void replace(Owner owner, String project, String milestone, List<String> caseIds, long historyId) {
        replace(project, caseIds.stream().map(caseId -> new Taken(new Lost(owner, milestone, caseId), historyId)).toList());
    }

    /** As {@link #replace(Owner, String, String, List, long)}, for drops of many owners and changes at once. */
    public void replace(String project, List<Taken> taken) {
        batchJdbc.batchUpdate("DELETE FROM test_scope_drop WHERE owner_entity = ? AND owner_id = ? AND milestone_id = ? "
                + "AND case_id = ?", taken, BATCH, (ps, row) -> {
                    ps.setString(1, row.where().owner().entity());
                    ps.setString(2, row.where().owner().id());
                    ps.setString(3, row.where().milestoneId());
                    ps.setString(4, row.where().caseId());
                });
        batchJdbc.batchUpdate("INSERT INTO test_scope_drop (owner_entity, owner_id, milestone_id, case_id, project_id, "
                + "history_id) VALUES (?, ?, ?, ?, ?, ?)", taken, BATCH, (ps, row) -> {
                    ps.setString(1, row.where().owner().entity());
                    ps.setString(2, row.where().owner().id());
                    ps.setString(3, row.where().milestoneId());
                    ps.setString(4, row.where().caseId());
                    ps.setString(5, project);
                    ps.setLong(6, row.historyId());
                });
    }

    /** The drops of a project of one of the cases, in the order of the owner, the milestone and the number. */
    public List<Lost> ofCases(String project, Collection<String> caseIds) {
        return InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT owner_entity, owner_id, milestone_id, case_id "
                + "FROM test_scope_drop WHERE project_id = :project AND case_id IN (:ids) "
                + "ORDER BY owner_entity, owner_id, milestone_id, case_id")
                .param("project", project).param("ids", chunk)
                .query((rs, _) -> new Lost(new Owner(rs.getString("owner_entity"), rs.getString("owner_id")),
                        rs.getString("milestone_id"), rs.getString("case_id")))
                .list());
    }

    /** Puts the new number of each case ({@code newIds} by the old one) in the place of the old one in these drops. */
    public void renumber(String project, List<Lost> lost, Map<String, String> newIds) {
        batchJdbc.batchUpdate("UPDATE test_scope_drop SET case_id = ? WHERE project_id = ? AND owner_entity = ? AND owner_id = ? "
                + "AND milestone_id = ? AND case_id = ?", lost, BATCH, (ps, row) -> {
                    ps.setString(1, newIds.get(row.caseId()));
                    ps.setString(2, project);
                    ps.setString(3, row.owner().entity());
                    ps.setString(4, row.owner().id());
                    ps.setString(5, row.milestoneId());
                    ps.setString(6, row.caseId());
                });
    }

    /**
     * Forgets the drops of a milestone whose case is back in it, and the drops, in whatever milestone, of the issues and tasks
     * whose scope holds a case of theirs again in this one.
     */
    public void deleteReturned(String milestone) {
        forgetOfWork(jdbc.sql(BACK).param("milestone", milestone).query((rs, _) -> back(rs)).list());
        forgetOfMilestone(milestone, jdbc.sql(DROPPED).param("milestone", milestone)
                .param("ofMilestone", HistoryEntity.MILESTONE.name()).query((rs, _) -> dropped(rs)).list());
    }

    /** As {@link #deleteReturned(String)}, after a change that can have returned only the cases of {@code caseIds}. */
    public void deleteReturned(String milestone, Collection<String> caseIds) {
        forgetOfWork(InLists.read(caseIds, chunk -> jdbc.sql(BACK + " AND m.case_id IN (:ids)")
                .param("milestone", milestone).param("ids", chunk).query((rs, _) -> back(rs)).list()));
        forgetOfMilestone(milestone, InLists.read(caseIds, chunk -> jdbc.sql(DROPPED + " AND case_id IN (:ids)")
                .param("milestone", milestone).param("ofMilestone", HistoryEntity.MILESTONE.name()).param("ids", chunk)
                .query((rs, _) -> dropped(rs)).list()));
    }

    /** Forgets the drops of an issue or a task, in whatever milestone, whose case its scope has again. */
    public void deleteReturned(Owner owner) {
        jdbc.sql("DELETE FROM test_scope_drop WHERE owner_entity = :entity AND owner_id = :id "
                + "AND EXISTS (SELECT 1 FROM test_scope_member m WHERE m.owner_entity = test_scope_drop.owner_entity "
                + "AND m.owner_id = test_scope_drop.owner_id AND m.case_id = test_scope_drop.case_id)")
                .param("entity", owner.entity()).param("id", owner.id()).update();
    }

    /** Deletes every drop of each owner and case, whatever milestone it names. */
    private void forgetOfWork(List<Back> returned) {
        // most changes return nothing: then no statement is prepared at all
        if (!returned.isEmpty()) {
            batchJdbc.batchUpdate("DELETE FROM test_scope_drop WHERE owner_entity = ? AND owner_id = ? AND case_id = ?",
                    returned, BATCH, (ps, row) -> {
                        ps.setString(1, row.owner().entity());
                        ps.setString(2, row.owner().id());
                        ps.setString(3, row.caseId());
                    });
        }
    }

    /**
     * Deletes those of the drops of a milestone whose case is linked to it again. The drops are read first and everything else
     * only for their cases: most changes find no drop, and a delete over the whole milestone would read its links and cases to
     * find nothing. The callers hold the row of the project, so nothing changes between the reads and the deletes.
     */
    private void forgetOfMilestone(String milestone, List<Dropped> drops) {
        if (drops.isEmpty()) {
            return;
        }
        String milestoneEntity = HistoryEntity.MILESTONE.name();
        String project = drops.getFirst().projectId();
        for (List<String> chunk : InLists.chunks(drops.stream().map(Dropped::caseId).toList(), 2)) {
            List<String> back = jdbc.sql("SELECT l.case_id FROM test_case_milestone l JOIN test_case c ON c.id = l.case_id "
                    + "WHERE l.project_id = :project AND l.milestone_id = :milestone AND l.case_id IN (:ids) "
                    + "AND l.disabled_flag = 0 AND c.id IN (:ids) AND c.state = :activeState")
                    .param("project", project).param("milestone", milestone).param("ids", chunk)
                    .param("activeState", TestCaseState.ACTIVE.token()).query((rs, _) -> rs.getString(1)).list();
            if (!back.isEmpty()) {
                jdbc.sql("DELETE FROM test_scope_drop WHERE milestone_id = :milestone AND owner_entity = :entity "
                        + "AND case_id IN (:ids)")
                        .param("milestone", milestone).param("entity", milestoneEntity).param("ids", back).update();
            }
        }
    }

    private static Dropped dropped(ResultSet rs) throws SQLException {
        return new Dropped(rs.getString(1), rs.getString(2));
    }

    private static Back back(ResultSet rs) throws SQLException {
        return new Back(new Owner(rs.getString(1), rs.getString(2)), rs.getString(3));
    }

    /** The cases that an issue or a task of the project lost and does not have again, in the order of their id. */
    public List<Drop> ofOwner(Owner owner, String project) {
        return jdbc.sql(DROPS + "WHERE d.owner_entity = :entity AND d.owner_id = :id AND d.project_id = :project "
                + "AND " + NOT_HELD_AGAIN + CaseNumbers.ORDER + ", d.history_id")
                .param("entity", owner.entity()).param("id", owner.id()).param("project", project)
                .query((rs, _) -> row(rs)).list();
    }

    /** How many cases a milestone, or work in it, lost. */
    public long countOfMilestone(String milestone) {
        return jdbc.sql("SELECT COUNT(DISTINCT d.case_id) FROM test_scope_drop d WHERE d.milestone_id = :milestone AND "
                + NOT_HELD_AGAIN)
                .param("milestone", milestone).query(Long.class).single();
    }

    /**
     * The ids after {@code afterCaseId} of the cases that a milestone, or work in it, lost and whose id or title contains
     * {@code contains} (null: every one), in the order of their numbers, at most {@code limit}.
     */
    public List<String> casePage(String milestone, @Nullable String contains, String afterCaseId, int limit) {
        String sql = "SELECT DISTINCT c.id, c.kind_code, c.kind_seq FROM test_scope_drop d "
                + "JOIN test_case c ON c.project_id = d.project_id AND c.id = d.case_id "
                + "WHERE d.milestone_id = :milestone AND " + NOT_HELD_AGAIN + "AND " + CaseNumbers.AFTER + (contains == null ? ""
                : "AND (LOWER(d.case_id) LIKE LOWER(:contains) ESCAPE '\\' OR LOWER(c.title) LIKE LOWER(:contains) ESCAPE '\\') ")
                + CaseNumbers.ORDER;
        var spec = jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count")).param("milestone", milestone)
                .params(CaseNumbers.startingAfter(afterCaseId)).param("row_count", limit);
        if (contains != null) {
            spec = spec.param("contains", LikePattern.contains(contains));
        }
        return spec.query((rs, _) -> rs.getString(1)).list();
    }

    /**
     * Those of the cases that the owner lost in the milestone by a change that was not an edit of the case itself (a link, a test
     * or a milestone took it out).
     */
    public Set<String> lostByOthers(Owner owner, String milestone, Collection<String> caseIds) {
        return Set.copyOf(InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT d.case_id FROM test_scope_drop d "
                + "JOIN history h ON h.id = d.history_id WHERE d.owner_entity = :entity AND d.owner_id = :id "
                + "AND d.milestone_id = :milestone AND d.case_id IN (:ids) AND (h.entity <> :testCase OR h.op <> :edit)")
                .param("entity", owner.entity()).param("id", owner.id()).param("milestone", milestone).param("ids", chunk)
                .param("testCase", HistoryEntity.TEST_CASE.name()).param("edit", HistoryOp.EDIT.name())
                .query((rs, _) -> rs.getString(1)).list()));
    }

    /** Who in a milestone lost each of the cases, in the order of the case. */
    public List<Drop> ofMilestone(String milestone, Collection<String> caseIds) {
        return InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql(DROPS + "WHERE d.milestone_id = :milestone "
                + "AND d.case_id IN (:ids) AND " + NOT_HELD_AGAIN
                + "ORDER BY c.kind_code, c.kind_seq, d.owner_entity, LENGTH(d.owner_id), d.owner_id")
                .param("milestone", milestone).param("ids", chunk).query((rs, _) -> row(rs)).list());
    }

    private static Drop row(ResultSet rs) throws SQLException {
        return new Drop(new Owner(rs.getString("owner_entity"), rs.getString("owner_id")), rs.getString("case_id"),
                rs.getString("title"), rs.getString("author_id"), UtcTime.readPresent(rs, "occurred_at"),
                rs.getString("reason"));
    }
}
