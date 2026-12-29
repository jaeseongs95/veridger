// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.LongStream;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Project;

/** Inserts the milestones and the test cases of one project as plain rows, for the tests of what refers to them. */
@RequiredArgsConstructor
public final class TestCaseRows {

    private final JdbcClient jdbc;
    private final Project project;
    private final Instant createdAt;

    /** Inserts an active milestone and answers its id. */
    public String milestone(String name, long sortOrder) {
        String projectId = project.id().value();
        String id = projectId + "|" + name;
        jdbc.sql("INSERT INTO milestone (id, project_id, name, sort_order, status) VALUES (:id, :project, :name, :sort, 'ACTIVE')")
                .param("id", id).param("project", projectId).param("name", name).param("sort", sortOrder).update();
        return id;
    }

    /** Inserts the active unit test cases 1 to {@code count} and answers their ids in that order. */
    public List<String> cases(int count) {
        return numbered(LongStream.rangeClosed(1, count).toArray());
    }

    /** Inserts active unit test cases with these numbers and answers their ids in that order. */
    public List<String> numbered(long... numbers) {
        List<String> ids = new ArrayList<>();
        for (long n : numbers) {
            String id = project.code().value() + "-TC-UNIT-" + String.format(Locale.ROOT, "%04d", n);
            jdbc.sql("INSERT INTO test_case (id, project_id, kind_code, kind_seq, case_no, title, purpose, test_ref_key, state, version, "
                    + "created_by, created_at, updated_by, updated_at) VALUES (:id, :project, 'UNIT', :n, :n, 'a case', 'a purpose', "
                    + ":ref, 'ACTIVE', 0, 'user:owner', :at, 'user:owner', :at)").param("id", id)
                    .param("project", project.id().value()).param("n", n).param("ref", "manual:" + id)
                    .param("at", UtcTime.toDb(createdAt)).update();
            ids.add(id);
        }
        return ids;
    }
}
