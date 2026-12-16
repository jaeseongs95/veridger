// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The row pin on a milestone's test summary ({@code test_ms_summary}) for completions and mutations that depend on the
 * milestone's test standing. Every milestone owns an eager {@code test_ms_summary} row from creation, so pinning it locks
 * exactly one row and serializes test-gate evaluations against concurrent result publications and link changes.
 */
@Repository
public class TestMilestonePin {

    private final JdbcClient jdbc;

    public TestMilestonePin(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Locks the summary row of the milestone without altering its version; false only when the milestone row does not exist. */
    public boolean pin(String project, String milestone) {
        return jdbc.sql("UPDATE test_ms_summary SET version = version WHERE project_id = :project AND milestone_id = :milestone")
                .param("project", project).param("milestone", milestone).update() == 1;
    }
}
