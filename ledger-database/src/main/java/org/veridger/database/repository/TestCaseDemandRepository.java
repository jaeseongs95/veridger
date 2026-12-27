// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.repository.TestScopeRepository.Owner;
import org.veridger.database.time.UtcTime;

/**
 * The test cases that a reviewer asked back when they returned an issue or a task. A row names the history row of the return, which
 * tells who asked for the case, when and why. Like every repository it joins the transaction of its caller and opens none; the
 * callers hold the row of the issue or task.
 */
@Repository
@RequiredArgsConstructor
public class TestCaseDemandRepository {

    /** One case that the work must have again, and the return that named it. */
    public record Demand(String caseId, String title, long historyId, String demandedBy, Instant demandedAt, String reason) {
    }

    /** One case that an issue or a task must have again, by its number. */
    public record Asked(Owner owner, String caseId) {
    }

    private static final int BATCH = 1000;

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;

    /** Asks the cases back with the return of {@code historyId}, in place of an earlier return that named one of them. */
    public void replace(Owner owner, String project, List<String> caseIds, long historyId) {
        delete(owner, caseIds);
        batchJdbc.batchUpdate("INSERT INTO test_case_demand (owner_entity, owner_id, case_id, project_id, history_id) "
                + "VALUES (?, ?, ?, ?, ?)", caseIds, BATCH, (ps, caseId) -> {
                    ps.setString(1, owner.entity());
                    ps.setString(2, owner.id());
                    ps.setString(3, caseId);
                    ps.setString(4, project);
                    ps.setLong(5, historyId);
                });
    }

    /** Asks for the cases no more. */
    public void delete(Owner owner, List<String> caseIds) {
        batchJdbc.batchUpdate("DELETE FROM test_case_demand WHERE owner_entity = ? AND owner_id = ? AND case_id = ?", caseIds,
                BATCH, (ps, caseId) -> {
                    ps.setString(1, owner.entity());
                    ps.setString(2, owner.id());
                    ps.setString(3, caseId);
                });
    }

    /** The requests of a project for one of the cases, in the order of the owner and of the number. */
    public List<Asked> ofCases(String project, Collection<String> caseIds) {
        return InLists.read(List.copyOf(caseIds), chunk -> jdbc.sql("SELECT owner_entity, owner_id, case_id FROM test_case_demand "
                + "WHERE project_id = :project AND case_id IN (:ids) ORDER BY owner_entity, owner_id, case_id")
                .param("project", project).param("ids", chunk)
                .query((rs, _) -> new Asked(new Owner(rs.getString("owner_entity"), rs.getString("owner_id")),
                        rs.getString("case_id")))
                .list());
    }

    /** Asks for the case under its new number ({@code newIds} by the old one) instead, by the same return. */
    public void renumber(String project, List<Asked> asked, Map<String, String> newIds) {
        batchJdbc.batchUpdate("UPDATE test_case_demand SET case_id = ? WHERE project_id = ? AND owner_entity = ? AND owner_id = ? "
                + "AND case_id = ?", asked, BATCH, (ps, row) -> {
                    ps.setString(1, newIds.get(row.caseId()));
                    ps.setString(2, project);
                    ps.setString(3, row.owner().entity());
                    ps.setString(4, row.owner().id());
                    ps.setString(5, row.caseId());
                });
    }

    /** The cases that the issue or task must have again, in the order of their numbers. */
    public List<Demand> ofOwner(Owner owner) {
        return jdbc.sql("SELECT d.case_id, c.title, d.history_id, h.author_id, h.occurred_at, h.reason FROM test_case_demand d "
                + "JOIN test_case c ON c.project_id = d.project_id AND c.id = d.case_id JOIN history h ON h.id = d.history_id "
                + "WHERE d.owner_entity = :entity AND d.owner_id = :id " + CaseNumbers.ORDER)
                .param("entity", owner.entity()).param("id", owner.id())
                .query((rs, _) -> new Demand(rs.getString("case_id"), rs.getString("title"), rs.getLong("history_id"),
                        rs.getString("author_id"), UtcTime.readPresent(rs, "occurred_at"), rs.getString("reason"))).list();
    }
}
