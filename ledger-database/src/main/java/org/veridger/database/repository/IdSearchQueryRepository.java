// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.domain.value.MaxRows;

/**
 * The search of the console by the number of a record: issues, specifications, tasks, decision records and test cases
 * whose id contains a text, whatever its case; those whose id ends with it first, then the newest.
 */
@Repository
public class IdSearchQueryRepository {

    /** One found record; {@code entity} is the token of its kind. */
    public record Hit(String entity, String id, String projectId, String title, String state) {
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public IdSearchQueryRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    public List<Hit> find(String text, @Nullable String project, MaxRows maxRows) {
        String where = (project == null ? " WHERE " : " WHERE project_id = :project AND ")
                + "LOWER(id) LIKE LOWER(:contains) ESCAPE '\\'";
        String sql = "SELECT entity, id, project_id, title, state FROM ("
                + "SELECT 'issue' AS entity, id, project_id, title, status AS state, created_at FROM issue" + where
                + " UNION ALL SELECT 'spec' AS entity, id, project_id, title, status AS state, created_at FROM spec" + where
                + " UNION ALL SELECT 'task' AS entity, id, project_id, title, state, created_at FROM task" + where
                + " UNION ALL SELECT 'adr' AS entity, id, project_id, title, status AS state, created_at FROM adr" + where
                + " UNION ALL SELECT 'test_case' AS entity, id, project_id, title, state, created_at FROM test_case" + where
                + ") found ORDER BY CASE WHEN LOWER(id) LIKE LOWER(:suffix) ESCAPE '\\' THEN 0 ELSE 1 END, "
                + "created_at DESC, id";
        JdbcClient.StatementSpec spec = jdbc.sql(sqlBuilder.applyLimit(sql, ":row_count"))
                .param("contains", LikePattern.contains(text))
                .param("suffix", LikePattern.endsWith(text))
                .param("row_count", maxRows.value());
        if (project != null) {
            spec = spec.param("project", project);
        }
        return spec.query((rs, _) -> new Hit(rs.getString("entity"), rs.getString("id"), rs.getString("project_id"),
                rs.getString("title"), rs.getString("state"))).list();
    }
}
