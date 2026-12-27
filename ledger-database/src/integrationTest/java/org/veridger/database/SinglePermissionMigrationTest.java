// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.GrantStateRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.schema.SchemaMigrator;
import org.veridger.database.support.SchemaCopy;
import org.veridger.database.support.SchemaFiles;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.veridger.testplatform.database.TestSql;

/**
 * The upgrade of the grants that hold one scope for several permissions ({@code V65__single_permissions.sql}): it is made as
 * of the time that the migrator gives to the file.
 */
@VeridgerKind("INT")
class SinglePermissionMigrationTest {

    private static final Instant NOW = Instant.parse("2026-12-20T09:00:00Z");
    private static final Instant GRANTED = NOW.minus(Duration.ofDays(9));
    private static final Instant USED = NOW.minus(Duration.ofDays(2));
    private static final Instant SOON = NOW.plus(Duration.ofDays(1));
    private static final Instant LATER = NOW.plus(Duration.ofDays(30));
    private static final Instant PAST = NOW.minus(Duration.ofDays(1));
    private static final List<Scope> OF_ISSUE = List.of(Scope.ISSUE_CREATE, Scope.ISSUE_UPDATE, Scope.MILESTONE_CREATE,
            Scope.MILESTONE_UPDATE);
    private static final List<Scope> OF_SPEC = List.of(Scope.ADR_CREATE, Scope.ADR_UPDATE, Scope.SPEC_CREATE,
            Scope.SPEC_UPDATE);
    private static final List<Scope> OF_TASK = List.of(Scope.TASK_CREATE,
            Scope.TASK_UPDATE);
    private static final List<Scope> OF_DELIVERABLE = List.of(Scope.DELIVERABLE_ADD, Scope.DELIVERABLE_EDIT,
            Scope.VERIFICATION_REC);

    @TempDir
    Path temp;

    /** The tables before the file, with a project. */
    private static JdbcClient withProject(SchemaCopy schema) {
        JdbcClient jdbc = TestSql.client(schema.dataSource());
        jdbc.sql("INSERT INTO project (id, code, title, version, created_by) VALUES ('P1', 'P1', 'One', 1, 'user:owner')")
                .update();
        return jdbc;
    }

    /** The migration of a release whose last file is V72, which closes the grants of the release criteria that V65 has made. */
    private SchemaMigrator migrator(SchemaCopy schema) {
        return SchemaFiles.migrator(schema.dataSource(), schema.name(),
                SchemaFiles.shippedUpTo(temp.resolve("v72"), 72).toUri().toString(), NOW);
    }

    private static void insert(JdbcClient jdbc, long id, String author, String scope, String token,
            @Nullable Instant expiresAt, @Nullable Instant revokedAt) {
        jdbc.sql("INSERT INTO session_grant (id, author_id, project_id, grant_scope, granted_by, granted_at, "
                + "expires_at, revoked_at, last_used_at, note, active_key, session_no) "
                + "VALUES (:id, :author, 'P1', :scope, 'user:owner', :grantedAt, :expiresAt, :revokedAt, :usedAt, :note, :key, 3)")
                .param("id", id).param("author", author).param("scope", scope)
                .param("grantedAt", UtcTime.toDb(GRANTED)).param("expiresAt", UtcTime.toDb(expiresAt))
                .param("revokedAt", UtcTime.toDb(revokedAt)).param("usedAt", UtcTime.toDb(USED)).param("note", "note " + id)
                .param("key", revokedAt == null ? author + "|P1|" + token : SessionGrant.revokedKey(id)).update();
    }

    /** One row as text: its scope, and whether it is open or closed under which key. */
    private static List<String> rows(JdbcClient jdbc, String author) {
        return jdbc.sql("SELECT id, grant_scope, revoked_at, active_key FROM session_grant WHERE author_id = ? ORDER BY id")
                .param(author).query((rs, _) -> rs.getString("grant_scope")
                        + (rs.getTimestamp("revoked_at") == null ? " open" : " closed " + rs.getString("active_key"))).list();
    }

    private static List<SessionGrant> live(JdbcClient jdbc, String author) {
        return new GrantStateRepository(jdbc).findLive(AuthorId.of(author), NOW);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9806")
    @Test
    @DisplayName("each old grant becomes one grant per permission with its expiry, note, last use and session, and the ids go on after them")
    void validGrantsAreSplit() {
        try (SchemaCopy schema = SchemaCopy.at(64)) {
            JdbcClient jdbc = withProject(schema);
            insert(jdbc, 10, "claude:a", "ISSUE", "issue", SOON, null);
            insert(jdbc, 11, "claude:a", "SPEC", "spec", null, null);
            insert(jdbc, 12, "claude:a", "TASK", "task", LATER, null);
            insert(jdbc, 13, "claude:a", "DELIVERABLE", "deliverable", null, null);
            insert(jdbc, 14, "claude:a", "VERIFY", "verify", null, null);
            // behind the largest id: the file brings it up first
            jdbc.sql("UPDATE id_counter SET issued_no = 12 WHERE name = 'SESSION_GRANT'").update();

            assertThat(migrator(schema).migrate()).startsWith(65).endsWith(72);

            List<SessionGrant> live = live(jdbc, "claude:a");
            assertThat(live).extracting(SessionGrant::scope).containsExactlyInAnyOrderElementsOf(
                    Stream.of(OF_ISSUE, OF_SPEC, OF_TASK, OF_DELIVERABLE, List.of(Scope.VERIFY)).flatMap(List::stream).toList());
            assertThat(live).allSatisfy(grant -> {
                assertThat(grant.activeKey()).isEqualTo(SessionGrant.liveKey(grant.authorId(), grant.projectId(), grant.scope()));
                assertThat(grant.grantedAt()).isEqualTo(GRANTED);
                assertThat(grant.lastUsedAt()).isEqualTo(USED);
                assertThat(grant.sessionNo()).isEqualTo(3);
            });
            assertThat(live).filteredOn(grant -> OF_ISSUE.contains(grant.scope()))
                    .allMatch(grant -> SOON.equals(grant.expiresAt()) && "note 10".equals(grant.note()));
            assertThat(live).filteredOn(grant -> OF_SPEC.contains(grant.scope())).allMatch(grant -> grant.expiresAt() == null);
            assertThat(live).filteredOn(grant -> OF_TASK.contains(grant.scope())).allMatch(grant -> LATER.equals(grant.expiresAt()));
            assertThat(rows(jdbc, "claude:a").subList(0, 5)).containsExactly("ISSUE closed revoked:10", "SPEC closed revoked:11",
                    "TASK closed revoked:12", "DELIVERABLE closed revoked:13", "VERIFY open");
            long largest = jdbc.sql("SELECT MAX(id) FROM session_grant").query(Long.class).single();
            assertThat(largest).isEqualTo(14 + 15);
            assertThat(new IdAllocator(jdbc).next(Counter.SESSION_GRANT)).isEqualTo(largest + 1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9807")
    @Test
    @DisplayName("where a session held a permission by both, the later expiry stays")
    void theLaterExpiryStays() {
        try (SchemaCopy schema = SchemaCopy.at(64)) {
            JdbcClient jdbc = withProject(schema);
            insert(jdbc, 1, "claude:b", "ISSUE", "issue", LATER, null);
            insert(jdbc, 2, "claude:b", "ISSUE_CREATE", "issue_create", SOON, null);
            insert(jdbc, 3, "claude:b", "ISSUE_UPDATE", "issue_update", null, null);
            insert(jdbc, 4, "claude:b", "MILESTONE_CREATE", "milestone_create", LATER, null);
            insert(jdbc, 5, "claude:b", "MILESTONE_UPDATE", "milestone_update", PAST, null);
            insert(jdbc, 6, "claude:c", "TASK", "task", null, null);
            insert(jdbc, 7, "claude:c", "TASK_CREATE", "task_create", LATER, null);

            migrator(schema).migrate();

            assertThat(live(jdbc, "claude:b")).extracting(SessionGrant::scope, SessionGrant::expiresAt).containsExactlyInAnyOrder(
                    tuple(Scope.ISSUE_CREATE, LATER),
                    tuple(Scope.ISSUE_UPDATE, null),
                    tuple(Scope.MILESTONE_CREATE, LATER),
                    tuple(Scope.MILESTONE_UPDATE, LATER));
            assertThat(rows(jdbc, "claude:b").subList(0, 5)).containsExactly("ISSUE closed revoked:1",
                    "ISSUE_CREATE closed revoked:2", "ISSUE_UPDATE open", "MILESTONE_CREATE open",
                    "MILESTONE_UPDATE closed revoked:5");
            assertThat(live(jdbc, "claude:c")).extracting(SessionGrant::scope).containsExactlyInAnyOrderElementsOf(OF_TASK);
            assertThat(live(jdbc, "claude:c")).allMatch(grant -> grant.expiresAt() == null);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9808")
    @Test
    @DisplayName("an old grant that expired is closed and gives nothing, and a revoked one stays as it was written")
    void expiredAndRevokedGrantsGiveNothing() {
        try (SchemaCopy schema = SchemaCopy.at(64)) {
            JdbcClient jdbc = withProject(schema);
            insert(jdbc, 1, "claude:d", "SPEC", "spec", PAST, null);
            insert(jdbc, 2, "claude:d", "TASK", "task", LATER, USED);
            // granted by a host whose clock is ahead of the database
            insert(jdbc, 3, "claude:e", "DELIVERABLE", "deliverable", null, null);
            jdbc.sql("UPDATE session_grant SET granted_at = :ahead WHERE id = 3").param("ahead", UtcTime.toDb(LATER)).update();

            migrator(schema).migrate();

            assertThat(rows(jdbc, "claude:d")).containsExactly("SPEC closed revoked:1", "TASK closed revoked:2");
            assertThat(jdbc.sql("SELECT revoked_at FROM session_grant WHERE id = 1")
                    .query((rs, _) -> UtcTime.readPresent(rs, "revoked_at")).single()).isEqualTo(NOW);
            assertThat(jdbc.sql("SELECT revoked_at FROM session_grant WHERE id = 2")
                    .query((rs, _) -> UtcTime.readPresent(rs, "revoked_at")).single()).isEqualTo(USED);
            assertThat(live(jdbc, "claude:e")).hasSize(OF_DELIVERABLE.size());
            assertThat(new GrantStateRepository(jdbc).hasLive(AuthorId.of("claude:e"), ProjectId.of("P1"), Scope.DELIVERABLE_ADD,
                    NOW)).isTrue();
        }
    }
}
