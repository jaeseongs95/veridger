// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.DefaultProjectRepository;
import org.veridger.database.support.SchemaCopy;
import org.veridger.testplatform.database.TestSql;

/** The one row of the default project in a new installation, which {@link DefaultProjectRepository} reads as an active project only. */
@VeridgerKind("INT")
class DefaultProjectRepositoryTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9470")
    @Test
    @DisplayName("a new installation has no default project; it is set, replaced and cleared, and an inactive project is not given as the default")
    void theDefaultProjectIsSetReplacedAndCleared() {
        try (SchemaCopy schema = SchemaCopy.latest()) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('p1', 'P1', 'First', 1, 'user:owner')")
                    .update();
            jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('p2', 'P2', 'Second', 1, 'user:owner')")
                    .update();

            DefaultProjectRepository repo = new DefaultProjectRepository(jdbc);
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
            jdbc.sql("UPDATE project SET active = 0 WHERE id = 'p1'").update();
            assertThat(repo.findDefaultProjectId()).isEmpty();

            // Setting null clears pointer cleanly
            repo.setDefaultProjectId(null);
            assertThat(jdbc.sql("SELECT project_id FROM default_project WHERE id = 1").query(String.class).optional())
                    .isEmpty();
        }
    }
}
