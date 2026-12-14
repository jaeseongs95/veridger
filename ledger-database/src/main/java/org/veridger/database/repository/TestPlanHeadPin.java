// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The pin of the head of the plan of a milestone ({@code test_plan_head}) for a completion that is decided on the results of the
 * milestone. A publication of results and a move of the head lock the row when they write it; the pin locks it without changing
 * it, so a completion waits for a publication that is not committed yet, and a publication waits for the completion.
 */
@Repository
public class TestPlanHeadPin {

    private final JdbcClient jdbc;

    public TestPlanHeadPin(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Locks the head of the plan of the milestone; false when the milestone has no head, so nothing was published for it. */
    public boolean pin(String project, String milestone) {
        return jdbc.sql("UPDATE test_plan_head SET version = version WHERE project_id = :project AND milestone_id = :milestone")
                .param("project", project).param("milestone", milestone).update() == 1;
    }
}
