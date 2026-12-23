// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Plain ANSI SQL persistence for the singleton {@code default_project} pointer selected by the owner in the admin
 * console. Always joins {@code project} with {@code active = 1} on reads so an inactive project is never returned.
 */
@Repository
public class DefaultProjectRepository {

    private final JdbcClient jdbc;

    public DefaultProjectRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Returns the active default project id, or empty when none is configured. */
    public Optional<String> findDefaultProjectId() {
        return jdbc.sql(
                "SELECT p.id FROM default_project d JOIN project p ON p.id = d.project_id "
                        + "WHERE d.id = 1 AND p.active = 1")
                .query(String.class)
                .optional();
    }

    /** Updates the singleton default project pointer ({@code null} clears it). */
    public void setDefaultProjectId(@Nullable String projectId) {
        jdbc.sql("UPDATE default_project SET project_id = :projectId WHERE id = 1")
                .param("projectId", projectId, Types.VARCHAR)
                .update();
    }

    /** Clears the default pointer if and only if it currently points to {@code projectId}; returns {@code true} if cleared. */
    public boolean clearIfMatches(String projectId) {
        return jdbc.sql("UPDATE default_project SET project_id = NULL WHERE id = 1 AND project_id = :projectId")
                .param("projectId", projectId)
                .update() > 0;
    }
}
