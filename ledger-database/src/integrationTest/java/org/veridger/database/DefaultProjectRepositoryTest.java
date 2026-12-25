// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.support.SchemaCopy;
import org.veridger.testing.database.TestDatabase;
import org.veridger.testing.database.TestSchemaServices;

/**
 * The one row of the default project in a new installation: its foreign key, the reads of {@link DefaultProjectRepository} that
 * give an active project only, and the rights of the application account on it.
 */
@VeridgerKind("INT")
class DefaultProjectRepositoryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9470")
    @Test
    @DisplayName("a new installation has no default project; the application account sets, replaces and clears it with SELECT and UPDATE only, a project that does not exist is refused, and an inactive project is not given as the default")
    void theDefaultProjectIsSetReplacedAndCleared() {
        try (SchemaCopy schema = SchemaCopy.latest()) {
            JdbcClient ownerJdbc = JdbcClient.create(schema.dataSource());
            ownerJdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('p1', 'P1', 'First', 1, 'user:owner')")
                    .update();
            ownerJdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('p2', 'P2', 'Second', 1, 'user:owner')")
                    .update();

            String appAccount = TestDatabase.shared().settings().appUser();
            schema.allowUsage(appAccount);
            TestSchemaServices.grants(schema.dataSource()).apply(appAccount);

            // The project must exist
            assertThatThrownBy(() -> ownerJdbc.sql("UPDATE default_project SET project_id = 'unknown' WHERE id = 1").update())
                    .isInstanceOf(DataIntegrityViolationException.class);

            // Least-privilege application account can SELECT and UPDATE, never INSERT or DELETE
            JdbcClient appJdbc = JdbcClient.create(schema.app());
            DefaultProjectRepository repo = new DefaultProjectRepository(appJdbc);

            assertThat(repo.findDefaultProjectId()).isEmpty();
            repo.setDefaultProjectId("p1");
            assertThat(repo.findDefaultProjectId()).contains("p1");

            // Switch default pointer to p2
            repo.setDefaultProjectId("p2");
            assertThat(repo.findDefaultProjectId()).contains("p2");

            // clearIfMatches ignores non-matching project id and clears matching id
            assertThat(repo.clearIfMatches("p1")).isFalse();
            assertThat(repo.findDefaultProjectId()).contains("p2");
            assertThat(repo.clearIfMatches("p2")).isTrue();
            assertThat(repo.findDefaultProjectId()).isEmpty();
            assertThat(repo.clearIfMatches("p2")).isFalse();

            // Active-only join guard: deactivating the project hides it even if pointer still references it
            repo.setDefaultProjectId("p1");
            assertThat(repo.findDefaultProjectId()).contains("p1");
            ownerJdbc.sql("UPDATE project SET active = 0 WHERE id = 'p1'").update();
            assertThat(repo.findDefaultProjectId()).isEmpty();

            // Setting null clears pointer cleanly
            repo.setDefaultProjectId(null);
            assertThat(ownerJdbc.sql("SELECT project_id FROM default_project WHERE id = 1").query(String.class).optional())
                    .isEmpty();

            // App account cannot DELETE or INSERT into default_project
            assertThatThrownBy(() -> appJdbc.sql("DELETE FROM default_project WHERE id = 1").update())
                    .isInstanceOf(DataAccessException.class);
            assertThatThrownBy(() -> appJdbc.sql("INSERT INTO default_project (id, project_id) VALUES (1, NULL)").update())
                    .isInstanceOf(DataAccessException.class);
        }
    }
}
