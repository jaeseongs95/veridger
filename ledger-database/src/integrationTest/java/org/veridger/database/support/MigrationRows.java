// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.time.Instant;
import java.util.List;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.time.UtcTime;

/** A project with a milestone and its test runs as plain rows that the schema of an earlier release takes, for upgrade tests. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class MigrationRows {

    /**
     * Inserts the project with its milestone {@code <project>-M}, which keeps test cases; its test gate counts the results of the
     * CI when {@code ciCounts}.
     */
    public static void addProject(JdbcClient jdbc, String project, boolean ciCounts, Instant at) {
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES (:id, :id, 'Title', 1, 'user:owner')")
                .param("id", project).update();
        jdbc.sql("INSERT INTO milestone (id, project_id, name) VALUES (:id, :project, 'Spring')")
                .param("id", project + "-M").param("project", project).update();
        for (String attribute : List.of("test_cases", "test_ci_gate")) {
            jdbc.sql("INSERT INTO project_attr (project_id, attr_name, val_key, val_text, main_flag, created_by, created_at) "
                    + "VALUES (:project, :attr, '-', :value, 0, 'user:owner', :at)").param("project", project)
                    .param("attr", attribute).param("value", ciCounts || "test_cases".equals(attribute) ? "Y" : "N")
                    .param("at", UtcTime.toDb(at)).update();
        }
    }

    /** Inserts the published run {@code <project>-R<no>} of the milestone, with one passed case. */
    public static void addRun(JdbcClient jdbc, String project, int no, String source, Instant at) {
        jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                + "created_by, created_at, published_at, version) VALUES (:id, :project, :milestone, :no, :id, :sha, :source, 1, "
                + "'PUBLISHED', :no, 1, 0, 0, 0, 0, 'ci:runner', :at, :at, 0)")
                .param("id", project + "-R" + no).param("project", project).param("milestone", project + "-M")
                .param("no", no).param("sha", "a".repeat(64)).param("source", source).param("at", UtcTime.toDb(at)).update();
    }
}
