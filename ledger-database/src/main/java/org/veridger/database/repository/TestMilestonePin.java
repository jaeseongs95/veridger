// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.LookupException;

/**
 * The row pin on a milestone's test summary ({@code test_ms_summary}) for completions and mutations that depend on the
 * milestone's test standing. Every milestone owns an eager {@code test_ms_summary} row from creation (and if an older
 * import path lacked one for an existing milestone, {@link #pin} creates it on demand before locking), so pinning
 * serializes test-gate evaluations against concurrent result publications and link changes.
 */
@Repository
public class TestMilestonePin {

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public TestMilestonePin(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /**
     * Locks the summary row of the milestone without altering its version. If the milestone exists in {@code milestone}
     * without a {@code test_ms_summary} row, creates the row first and then locks it.
     *
     * @throws LookupException NOT_FOUND when the project has no such milestone: nothing could be pinned, so the work that
     *         wanted the pin does not go on without it
     */
    public void pin(String project, String milestone) {
        if (lockRow(project, milestone)) {
            return;
        }
        boolean milestoneExists = jdbc.sql("SELECT COUNT(*) FROM milestone WHERE project_id = :project AND id = :milestone")
                .param("project", project).param("milestone", milestone).query(Long.class).single() > 0;
        if (!milestoneExists) {
            throw new LookupException(LookupCode.NOT_FOUND, List.of("milestone", milestone));
        }
        // a row that a transaction in flight inserts is waited for; either way the transaction stays usable for the lock
        TestRunRepository.insertEmptySummary(sqlBuilder, jdbc, project, milestone);
        if (!lockRow(project, milestone)) {
            throw new IllegalStateException("the test summary of milestone " + milestone + " could not be locked");
        }
    }

    private boolean lockRow(String project, String milestone) {
        return jdbc.sql("UPDATE test_ms_summary SET version = version WHERE project_id = :project AND milestone_id = :milestone")
                .param("project", project).param("milestone", milestone).update() == 1;
    }
}
