// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.support.SchemaCopy;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.testplatform.database.TestSql;

/** The upgrade that takes the release criteria away ({@code V72__no_release_criteria.sql}). */
@VeridgerKind("INT")
class CriteriaRemovalMigrationTest {

    private static final Instant NOW = Instant.parse("2026-12-27T09:00:00Z");
    private static final Instant GRANTED = NOW.minus(Duration.ofDays(9));
    private static final Instant REVOKED = NOW.minus(Duration.ofDays(2));
    private static final Instant AHEAD = NOW.plus(Duration.ofHours(1));

    @TempDir
    Path temp;

    private static void grant(JdbcClient jdbc, long id, String scope, Instant grantedAt, @Nullable Instant revokedAt) {
        jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, revoked_at, "
                + "active_key, session_no) VALUES (:id, 'claude:a', 'P1', :scope, 'user:owner', :grantedAt, :revokedAt, :key, 1)")
                .param("id", id).param("scope", scope).param("grantedAt", UtcTime.toDb(grantedAt))
                .param("revokedAt", UtcTime.toDb(revokedAt))
                .param("key", revokedAt == null ? "claude:a|P1|" + scope : "revoked:" + id).update();
    }

    private static @Nullable Instant revokedAt(JdbcClient jdbc, long id) {
        return jdbc.sql("SELECT revoked_at FROM session_grant WHERE id = :id").param("id", id)
                .query((rs, _) -> UtcTime.read(rs, "revoked_at")).optional().orElse(null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10325")
    @Test
    @DisplayName("the permissions of the release criteria are closed as of the upgrade and the tables are gone, while the "
            + "history of the criteria and the other permissions stay")
    void theCriteriaAreGoneAndTheirHistoryStays() {
        try (SchemaCopy schema = SchemaCopy.at(71)) {
            JdbcClient jdbc = TestSql.client(schema.dataSource());
            SchemaFiles.seedStatements("CriteriaRemovalMigrationTest-criteria.sql").forEach(row -> jdbc.sql(row).update());
            grant(jdbc, 1, "CRITERION_CREATE", GRANTED, null);
            // granted by a host whose clock is ahead of the one that upgrades
            grant(jdbc, 2, "CRITERION_UPDATE", AHEAD, null);
            grant(jdbc, 3, "CRITERION_UPDATE", GRANTED, REVOKED);
            grant(jdbc, 4, "TASK_CREATE", GRANTED, null);

            assertThat(SchemaFiles.migrator(schema.dataSource(), schema.name(),
                    SchemaFiles.shippedUpTo(temp.resolve("v72"), 72).toUri().toString(), NOW).migrate()).containsExactly(72);

            assertThat(revokedAt(jdbc, 1)).isEqualTo(NOW);
            assertThat(revokedAt(jdbc, 2)).isEqualTo(AHEAD);
            assertThat(revokedAt(jdbc, 3)).isEqualTo(REVOKED);
            assertThat(revokedAt(jdbc, 4)).isNull();
            assertThat(jdbc.sql("SELECT active_key FROM session_grant ORDER BY id").query(String.class).list())
                    .containsExactly("revoked:1", "revoked:2", "revoked:3", "claude:a|P1|TASK_CREATE");
            assertThat(jdbc.sql("SELECT grant_scope FROM grant_preset_scope WHERE preset_id = 'worker'").query(String.class).list())
                    .containsExactly("TASK_CREATE");
            assertThat(jdbc.sql("SELECT table_name FROM information_schema.tables WHERE LOWER(table_schema) = :schema "
                    + "AND LOWER(table_name) IN ('milestone_criterion', 'criterion_link', 'criterion_version_link')")
                    .param("schema", schema.name().toLowerCase(Locale.ROOT)).query(String.class).list()).isEmpty();
            assertThat(jdbc.sql("SELECT entity_id FROM history WHERE entity = 'CRITERION'").query(String.class).list())
                    .containsExactly("P1-C-1");
        }
    }
}
