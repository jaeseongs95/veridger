// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The row pin on a milestone's test summary ({@code test_ms_summary}) for completions and mutations that depend on the
 * milestone's test standing. Every milestone owns an eager {@code test_ms_summary} row from creation (and if an older
 * import path lacked one for an existing milestone, {@link #pin} creates it on demand before locking), so pinning
 * serializes test-gate evaluations against concurrent result publications and link changes.
 */
@Repository
public class TestMilestonePin {

    private static final Logger LOG = LoggerFactory.getLogger(TestMilestonePin.class);

    private final JdbcClient jdbc;

    public TestMilestonePin(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Locks the summary row of the milestone without altering its version. If the milestone exists in {@code milestone}
     * without a {@code test_ms_summary} row, creates the row first and then locks it; returns {@code false} only when
     * no such milestone exists.
     */
    public boolean pin(String project, String milestone) {
        if (lockRow(project, milestone)) {
            return true;
        }
        boolean milestoneExists = jdbc.sql("SELECT COUNT(*) FROM milestone WHERE project_id = :project AND id = :milestone")
                .param("project", project).param("milestone", milestone).query(Long.class).single() > 0;
        if (!milestoneExists) {
            return false;
        }
        try {
            jdbc.sql("INSERT INTO test_ms_summary (project_id, milestone_id, member_count, pass_count, fail_count, "
                    + "not_run_count, waived_count, publish_seq, version) "
                    + "VALUES (:project, :milestone, 0, 0, 0, 0, 0, 0, 0)")
                    .param("project", project).param("milestone", milestone).update();
        } catch (DuplicateKeyException e) {
            LOG.debug("concurrent transaction inserted test_ms_summary for {}/{}", project, milestone, e);
        }
        return lockRow(project, milestone);
    }

    private boolean lockRow(String project, String milestone) {
        return jdbc.sql("UPDATE test_ms_summary SET version = version WHERE project_id = :project AND milestone_id = :milestone")
                .param("project", project).param("milestone", milestone).update() == 1;
    }
}
