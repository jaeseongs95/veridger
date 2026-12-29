// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.CodeCoverage;
import org.veridger.domain.rule.TestRunState;

/** The code coverage that test runs reported. */
@Repository
@RequiredArgsConstructor
public class TestRunCoverageRepository {

    /** The coverage of a published run of a milestone. */
    public record OfMilestone(String milestoneId, String milestoneName, String runId, Instant publishedAt,
            CodeCoverage coverage) {
    }

    private static final String NUMBERS = "c.commit_sha, c.line_total, c.line_covered, c.branch_total, c.branch_covered";
    private static final String PUBLISHED = "SELECT m.id, m.name, c.run_id, r.published_at, " + NUMBERS + " FROM test_run_coverage c "
            + "JOIN test_run r ON r.id = c.run_id JOIN milestone m ON m.id = r.milestone_id "
            + "WHERE r.project_id = :project AND r.state = :published AND ";

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    /** Stores the coverage of a run, which has none yet. */
    public void insert(String runId, CodeCoverage coverage) {
        jdbc.sql("INSERT INTO test_run_coverage (run_id, commit_sha, line_total, line_covered, branch_total, branch_covered) "
                + "VALUES (:run, :commitSha, :lines, :linesCovered, :branches, :branchesCovered)")
                .param("run", runId).param("commitSha", coverage.commit())
                .param("lines", coverage.lines().total()).param("linesCovered", coverage.lines().covered())
                .param("branches", coverage.branches().total()).param("branchesCovered", coverage.branches().covered()).update();
    }

    /** The coverages of the runs that have one, by the id of the run. */
    public Map<String, CodeCoverage> ofRuns(Collection<String> runIds) {
        Map<String, CodeCoverage> found = new HashMap<>();
        for (List<String> chunk : InLists.chunks(runIds)) {
            jdbc.sql("SELECT c.run_id, " + NUMBERS + " FROM test_run_coverage c WHERE c.run_id IN (:ids)").param("ids", chunk)
                    .query(rs -> {
                        found.put(rs.getString("run_id"), coverage(rs));
                    });
        }
        return found;
    }

    /** The coverage of the milestone: that of its latest published run which reported one. */
    public Optional<OfMilestone> latest(String project, String milestoneId) {
        return jdbc.sql(sqlBuilder.applyLimit(PUBLISHED + "m.id = :milestone ORDER BY r.publish_seq DESC", ":row_count"))
                .param("project", project).param("published", TestRunState.PUBLISHED.name()).param("milestone", milestoneId)
                .param("row_count", 1).query((rs, _) -> ofMilestone(rs)).optional();
    }

    /** The coverage of the nearest milestone before this one, in the order of the project, that has one. */
    public Optional<OfMilestone> latestBefore(String project, String milestoneId) {
        return jdbc.sql(sqlBuilder.applyLimit(PUBLISHED + "m.project_id = :project AND m.sort_order < (SELECT s.sort_order "
                + "FROM milestone s WHERE s.id = :milestone) ORDER BY m.sort_order DESC, r.publish_seq DESC", ":row_count"))
                .param("project", project).param("published", TestRunState.PUBLISHED.name()).param("milestone", milestoneId)
                .param("row_count", 1).query((rs, _) -> ofMilestone(rs)).optional();
    }

    private static OfMilestone ofMilestone(ResultSet rs) throws SQLException {
        return new OfMilestone(rs.getString("id"), rs.getString("name"), rs.getString("run_id"),
                Objects.requireNonNull(UtcTime.fromDb(rs.getObject("published_at", LocalDateTime.class))), coverage(rs));
    }

    private static CodeCoverage coverage(ResultSet rs) throws SQLException {
        return new CodeCoverage(rs.getString("commit_sha"),
                new CodeCoverage.Part(rs.getLong("line_total"), rs.getLong("line_covered")),
                new CodeCoverage.Part(rs.getLong("branch_total"), rs.getLong("branch_covered")));
    }
}
