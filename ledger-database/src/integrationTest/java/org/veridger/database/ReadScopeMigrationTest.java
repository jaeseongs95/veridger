// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.schema.MigrationFile;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.schema.SchemaProperties;
import org.veridger.database.support.Databases;
import org.veridger.database.support.LedgerDatabaseExtension;
import org.veridger.database.support.TestClock;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.testing.database.TestSchema;
import org.veridger.testing.database.TestSchemaServices;

/**
 * Upgrade tests for V53 ({@code V53__read_scope.sql}): verifies that live project grants receive a one-time
 * {@code READ} backfill preserving expiry bounds and session generation, revoked-only pairs do not receive
 * {@code READ}, {@code id_counter(SESSION_GRANT)} advances past backfilled ids, and {@link GrantStateRepository#liveReadProjectIds}
 * returns exact-case live read projects only.
 */
@ExtendWith(LedgerDatabaseExtension.class)
class ReadScopeMigrationTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00Z");
    private static final List<MigrationFile> SHIPPED = MigrationFile.load(new PathMatchingResourcePatternResolver(),
            SchemaProperties.DEFAULT_LOCATION);

    @TempDir
    Path temp;

    private Path filesUpTo(int last) {
        try {
            Path dir = Files.createDirectories(temp.resolve("v" + last));
            for (MigrationFile file : SHIPPED) {
                if (file.version() <= last) {
                    Files.writeString(dir.resolve(file.fileName()), file.text(), StandardCharsets.UTF_8);
                }
            }
            return dir;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Test
    @DisplayName("V53 backfills READ once per non-revoked (author, project), preserves expiry bounds, skips revoked-only pairs, and advances id_counter")
    void v53BackfillsReadGrantsAndAdvancesCounter(Databases databases) {
        TestSchema schema = databases.newSchema();
        SchemaMigrator to52 = TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(filesUpTo(52).toUri().toString(), true, schema.name()), new TestClock(T0));
        assertThat(to52.migrate()).hasSize(52);

        JdbcClient jdbc = JdbcClient.create(schema.dataSource());
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'One', 1, 'user:owner')")
                .update();
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P2', 'P2', 'Two', 1, 'user:owner')")
                .update();

        // alice on P1: one permanent grant + one expiring grant -> READ should be permanent (expires_at = NULL), session_no = 2
        Instant granted1 = Instant.parse("2026-12-01T00:00:00Z");
        Instant granted2 = Instant.parse("2026-12-02T00:00:00Z");
        Instant future1 = Instant.parse("2026-12-20T00:00:00Z");
        Instant future2 = Instant.parse("2026-12-25T00:00:00Z");
        Instant past = Instant.parse("2026-12-05T00:00:00Z");

        insertGrant(jdbc, 10, "claude:alice", "P1", "ISSUE_CREATE", granted1, future1, null, 1);
        insertGrant(jdbc, 11, "claude:alice", "P1", "TASK_UPDATE", granted2, null, null, 2);

        // alice on P2: only expiring grants -> READ should expire at MAX(expires_at) = future2
        insertGrant(jdbc, 12, "claude:alice", "P2", "ISSUE_CREATE", granted1, future1, null, 1);
        insertGrant(jdbc, 13, "claude:alice", "P2", "SPEC_CREATE", granted2, future2, null, 1);

        // bob on P1: all grants already revoked -> NO READ grant
        insertGrant(jdbc, 14, "claude:bob", "P1", "ISSUE_CREATE", granted1, null, granted2, 1);

        // carol on P1: only expired non-revoked grant -> READ gets the same past expires_at (still expired at T0)
        insertGrant(jdbc, 15, "claude:carol", "P1", "ISSUE_CREATE", granted1, past, null, 1);

        // Simulate id_counter behind MAX(session_grant.id) to verify V53 syncs it first
        jdbc.sql("UPDATE id_counter SET issued_no = 12 WHERE name = 'SESSION_GRANT'").update();

        SchemaMigrator to53 = TestSchemaServices.migrator(schema.dataSource(),
                new SchemaProperties(filesUpTo(53).toUri().toString(), true, schema.name()), new TestClock(T0));
        assertThat(to53.migrate()).containsExactly(53);

        List<Map<String, Object>> reads = jdbc.sql(
                "SELECT id, author_id, project_id, grant_scope, granted_by, granted_at, expires_at, revoked_at, active_key, session_no "
                        + "FROM session_grant WHERE grant_scope = 'READ' ORDER BY author_id, project_id")
                .query().listOfRows();
        assertThat(reads).hasSize(3);

        Map<String, Object> aliceP1 = reads.getFirst();
        assertThat(aliceP1.get("author_id")).isEqualTo("claude:alice");
        assertThat(aliceP1.get("project_id")).isEqualTo("P1");
        assertThat(aliceP1.get("expires_at")).isNull();
        assertThat(aliceP1.get("active_key")).isEqualTo("claude:alice|P1|read");
        assertThat(((Number) aliceP1.get("session_no")).longValue()).isEqualTo(2L);

        Map<String, Object> aliceP2 = reads.get(1);
        assertThat(aliceP2.get("author_id")).isEqualTo("claude:alice");
        assertThat(aliceP2.get("project_id")).isEqualTo("P2");
        assertThat(aliceP2.get("expires_at")).isNotNull();
        assertThat(aliceP2.get("active_key")).isEqualTo("claude:alice|P2|read");

        Map<String, Object> carolP1 = reads.get(2);
        assertThat(carolP1.get("author_id")).isEqualTo("claude:carol");
        assertThat(carolP1.get("project_id")).isEqualTo("P1");

        long maxId = jdbc.sql("SELECT MAX(id) FROM session_grant").query(Long.class).single();
        long counter = jdbc.sql("SELECT issued_no FROM id_counter WHERE name = 'SESSION_GRANT'").query(Long.class).single();
        assertThat(counter).isGreaterThanOrEqualTo(maxId);

        // Next IdAllocator.next(SESSION_GRANT) must not collide with any backfilled id
        long nextId = new IdAllocator(jdbc).next(Counter.SESSION_GRANT);
        assertThat(nextId).isGreaterThan(maxId);
        insertGrant(jdbc, nextId, "claude:bob", "P2", "READ", T0, null, null, 1);

        // Verify GrantStateRepository.liveReadProjectIds respects expiry and exact author case
        GrantStateRepository repo = new GrantStateRepository(jdbc);
        assertThat(repo.liveReadProjectIds(AuthorId.of("claude:alice"), T0))
                .containsExactlyInAnyOrder(ProjectId.of("P1"), ProjectId.of("P2"));
        assertThat(repo.liveReadProjectIds(AuthorId.of("claude:alice"), future2))
                .containsExactly(ProjectId.of("P1"));
        assertThat(repo.liveReadProjectIds(AuthorId.of("claude:ALICE"), T0)).isEmpty();
        assertThat(repo.liveReadProjectIds(AuthorId.of("claude:carol"), T0)).isEmpty();
        assertThat(repo.liveReadProjectIds(AuthorId.of("claude:bob"), T0))
                .containsExactly(ProjectId.of("P2"));
        assertThat(repo.hasLive(AuthorId.of("claude:alice"), ProjectId.of("P1"), Scope.READ, T0)).isTrue();
    }

    private static void insertGrant(JdbcClient jdbc, long id, String author, String project, String scope,
            Instant grantedAt, Instant expiresAt, Instant revokedAt, long sessionNo) {
        String activeKey = revokedAt == null
                ? SessionGrant.liveKey(AuthorId.of(author), ProjectId.of(project), Scope.valueOf(scope))
                : SessionGrant.revokedKey(id);
        jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, "
                + "expires_at, revoked_at, last_used_at, note, active_key, session_no) "
                + "VALUES (:id, :author, :project, :scope, 'user:owner', :grantedAt, :expiresAt, :revokedAt, NULL, NULL, :key, :sessionNo)")
                .param("id", id)
                .param("author", author)
                .param("project", project)
                .param("scope", scope)
                .param("grantedAt", UtcTime.toDb(grantedAt))
                .param("expiresAt", UtcTime.toDb(expiresAt))
                .param("revokedAt", UtcTime.toDb(revokedAt))
                .param("key", activeKey)
                .param("sessionNo", sessionNo)
                .update();
    }
}
