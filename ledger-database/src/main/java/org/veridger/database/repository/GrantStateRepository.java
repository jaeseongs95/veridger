// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.SessionGrant;
import org.veridger.domain.rule.LockOrder;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.ProjectId;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * State changes of session grants as plain ANSI statements. The conditional UPDATE of {@link #markUsed} is the check of the
 * write and a real write of it (it stamps the last use): the race with a revocation is decided by the number of rows it
 * affects, one for a live grant and none for a grant that a committed revocation closed, and the write whose check affects
 * none ends with the translated SESSION_NOT_GRANTED. That the database makes a concurrent revocation of the same row wait
 * until the write's transaction ends is what any UPDATE of a row does; no statement exists only for that (principle 4.4).
 */
@Repository
public class GrantStateRepository {

    private final JdbcClient jdbc;

    public GrantStateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Read-only pre-check that the author holds a live grant (not revoked, not expired) for the scope without taking a
     * row lock on {@code session_grant}. Uses the unique {@code active_key} ({@code uq_session_grant_active}) directly
     * so historical revoked rows for the same author/project/scope are never scanned. Write operations use this in
     * {@code WriteGate.open} and acquire the {@code session_grant} row lock via {@link #markUsed} in {@link LockOrder}
     * after entity pins.
     */
    public boolean hasLive(AuthorId author, ProjectId project, Scope scope, Instant now) {
        String activeKey = SessionGrant.liveKey(author, project, scope);
        return jdbc.sql("SELECT active_key FROM session_grant "
                + "WHERE active_key = :activeKey AND (expires_at IS NULL OR expires_at > :now)")
                .param("activeKey", activeKey)
                .param("now", UtcTime.toDb(now))
                .query(String.class)
                .list()
                .stream()
                .anyMatch(found -> Objects.equals(activeKey, found));
    }

    /**
     * True when the author holds a live grant (not revoked, not expired) for the scope and its last use is stamped (the
     * affected row count of the conditional UPDATE is the answer); false when no live grant exists. Targets
     * {@code active_key} ({@code uq_session_grant_active}) directly and verifies exact character case in Java so
     * case-insensitive DBMS collations cannot match another session's grant.
     */
    public boolean markUsed(AuthorId author, ProjectId project, Scope scope, Instant now) {
        String activeKey = SessionGrant.liveKey(author, project, scope);
        Optional<Long> exactId = jdbc.sql("SELECT id, active_key FROM session_grant "
                + "WHERE active_key = :activeKey AND (expires_at IS NULL OR expires_at > :now)")
                .param("activeKey", activeKey)
                .param("now", UtcTime.toDb(now))
                .query((rs, n) -> new MatchedKey(rs.getLong("id"), rs.getString("active_key")))
                .list()
                .stream()
                .filter(row -> Objects.equals(activeKey, row.activeKey()))
                .map(MatchedKey::id)
                .findFirst();
        if (exactId.isEmpty()) {
            return false;
        }
        return jdbc.sql("UPDATE session_grant SET last_used_at = :now "
                + "WHERE id = :id AND active_key = :activeKey AND (expires_at IS NULL OR expires_at > :now)")
                .param("now", UtcTime.toDb(now))
                .param("id", exactId.orElseThrow())
                .param("activeKey", activeKey)
                .update() == 1;
    }

    private record MatchedKey(long id, String activeKey) {
    }

    /** Revokes one live grant; false when it is already revoked or does not exist. */
    public boolean revoke(long id, Instant now) {
        return jdbc.sql("UPDATE session_grant SET revoked_at = :now, active_key = :key "
                + "WHERE id = :id AND revoked_at IS NULL")
                .param("now", UtcTime.toDb(now))
                .param("key", SessionGrant.revokedKey(id))
                .param("id", id)
                .update() == 1;
    }

    /** One grant row to revoke, with what {@link LockOrder} sorts by. */
    private record LiveRow(long id, String author, ProjectId project, Scope scope) {
    }

    /**
     * Revokes the live grants of an author, optionally narrowed to a project and a scope, and returns how many.
     * Grants that were revoked meanwhile by someone else are not counted. The rows are read without a lock, filtered by
     * exact case in Java, sorted in Java by {@link LockOrder} (the order in which the write gate locks the same rows,
     * which no collation of the database changes) and updated one by one in that order, so a revocation and a write of
     * the same author never wait for each other.
     */
    public int revokeLive(AuthorId author, ProjectId project, Scope scope, Instant now) {
        // a read of the live grants and then a conditional update of each, in the transaction of the calling service method
        String sql = "SELECT id, author_id, project_id, grant_scope FROM session_grant WHERE author_id = :author AND revoked_at IS NULL";
        if (project != null) {
            sql += " AND project_id = :project";
        }
        if (scope != null) {
            sql += " AND grant_scope = :scope";
        }
        JdbcClient.StatementSpec spec = jdbc.sql(sql).param("author", author.value());
        if (project != null) {
            spec = spec.param("project", project.value());
        }
        if (scope != null) {
            spec = spec.param("scope", scope.name());
        }
        int revoked = 0;
        List<LiveRow> rows = new ArrayList<>(spec.query((rs, n) -> new LiveRow(rs.getLong("id"),
                rs.getString("author_id"), ProjectId.of(rs.getString("project_id")),
                Scope.valueOf(rs.getString("grant_scope")))).list().stream()
                .filter(row -> Objects.equals(author.value(), row.author())
                        && (project == null || Objects.equals(project, row.project()))
                        && (scope == null || scope == row.scope()))
                .toList());
        rows.sort(LockOrder.<LiveRow>grant(LiveRow::project, LiveRow::scope).thenComparingLong(LiveRow::id));
        for (LiveRow row : rows) {
            if (revoke(row.id(), now)) {
                revoked++;
            }
        }
        return revoked;
    }

    /**
     * Distinct projects on which {@code author} currently holds a live {@link Scope#READ} grant at {@code now},
     * verifying exact author character case in Java.
     */
    public Set<ProjectId> liveReadProjectIds(AuthorId author, Instant now) {
        List<ReadGrantRow> rows = jdbc.sql(
                "SELECT author_id, project_id FROM session_grant "
                        + "WHERE author_id = :author AND grant_scope = 'READ' AND revoked_at IS NULL "
                        + "AND (expires_at IS NULL OR expires_at > :now) ORDER BY project_id")
                .param("author", author.value())
                .param("now", UtcTime.toDb(now))
                .query((rs, n) -> new ReadGrantRow(rs.getString("author_id"), ProjectId.of(rs.getString("project_id"))))
                .list();
        Set<ProjectId> out = new LinkedHashSet<>();
        for (ReadGrantRow row : rows) {
            if (Objects.equals(author.value(), row.author())) {
                out.add(row.project());
            }
        }
        return Set.copyOf(out);
    }

    private record ReadGrantRow(String author, ProjectId project) {
    }

    /**
     * Distinct authors holding at least one live grant on {@code project} at {@code now}, verifying exact project
     * character case in Java so case-insensitive DBMS collations cannot mix projects.
     */
    public Set<String> liveAuthorsOfProject(ProjectId project, Instant now) {
        List<ReadGrantRow> rows = jdbc.sql("SELECT DISTINCT author_id, project_id FROM session_grant "
                + "WHERE project_id = :project AND revoked_at IS NULL AND (expires_at IS NULL OR expires_at > :now)")
                .param("project", project.value())
                .param("now", UtcTime.toDb(now))
                .query((rs, n) -> new ReadGrantRow(rs.getString("author_id"), ProjectId.of(rs.getString("project_id"))))
                .list();
        Set<String> out = new LinkedHashSet<>();
        for (ReadGrantRow row : rows) {
            if (Objects.equals(project, row.project())) {
                out.add(row.author());
            }
        }
        return Set.copyOf(out);
    }

    /** Whether any author holds a live grant for {@code scope} on {@code project} at {@code now}. */
    public boolean hasLiveScopeOnProject(ProjectId project, Scope scope, Instant now) {
        return jdbc.sql("SELECT project_id FROM session_grant "
                + "WHERE project_id = :project AND grant_scope = :scope AND revoked_at IS NULL "
                + "AND (expires_at IS NULL OR expires_at > :now)")
                .param("project", project.value())
                .param("scope", scope.name())
                .param("now", UtcTime.toDb(now))
                .query(String.class)
                .list()
                .stream()
                .anyMatch(found -> Objects.equals(project.value(), found));
    }

    /** The live grants of an author at {@code now}, ordered by project and scope. */
    public List<SessionGrant> findLive(AuthorId author, Instant now) {
        return findLive(author, null, now);
    }

    /** Narrows the read to the target project when supplied and verifies exact IDs in Java. */
    public List<SessionGrant> findLive(AuthorId author, ProjectId project, Instant now) {
        JdbcClient.StatementSpec query = project == null
                ? jdbc.sql(LIVE_BY_AUTHOR + LIVE_EXPIRY_AND_ORDER)
                : jdbc.sql(LIVE_BY_AUTHOR + "AND project_id = :project " + LIVE_EXPIRY_AND_ORDER)
                        .param("project", project.value());
        return new ArrayList<>(query.param("author", author.value())
                .param("now", UtcTime.toDb(now))
                .query(GRANT_ROW).list().stream()
                .filter(grant -> Objects.equals(author, grant.authorId())
                        && (project == null || Objects.equals(project, grant.projectId())))
                .toList());
    }

    /** The live grants of every author at {@code now}, ordered by author, project and scope (the admin list). */
    public List<SessionGrant> findAllLive(Instant now) {
        return new ArrayList<>(jdbc.sql(LIVE_COLUMNS
                + "WHERE revoked_at IS NULL AND (expires_at IS NULL OR expires_at > :now) "
                + "ORDER BY author_id, project_id, grant_scope")
                .param("now", UtcTime.toDb(now))
                .query(GRANT_ROW)
                .list());
    }

    /** The live grants of the given authors at {@code now}, ordered by author, project and scope (the grants of one page of the admin list). */
    public List<SessionGrant> findLiveOf(List<String> authors, Instant now) {
        Set<String> wanted = new HashSet<>(authors);
        List<SessionGrant> found = new ArrayList<>();
        for (int start = 0; start < authors.size(); start += IN_CHUNK_SIZE) {
            List<String> batch = authors.subList(start, Math.min(start + IN_CHUNK_SIZE, authors.size()));
            found.addAll(jdbc.sql(LIVE_COLUMNS + "WHERE author_id IN (:authors) AND revoked_at IS NULL "
                    + "AND (expires_at IS NULL OR expires_at > :now) ORDER BY author_id, project_id, grant_scope")
                    .param("authors", batch)
                    .param("now", UtcTime.toDb(now))
                    .query(GRANT_ROW)
                    .list().stream()
                    .filter(grant -> wanted.contains(grant.authorId().value()))
                    .toList());
        }
        return found;
    }

    private static final int IN_CHUNK_SIZE = 500;

    private static final String LIVE_COLUMNS = "SELECT id, author_id, project_id, grant_scope, granted_by, granted_at, "
            + "expires_at, revoked_at, last_used_at, note, active_key, session_no FROM session_grant ";

    private static final String LIVE_BY_AUTHOR = LIVE_COLUMNS
            + "WHERE author_id = :author AND revoked_at IS NULL ";
    private static final String LIVE_EXPIRY_AND_ORDER = "AND (expires_at IS NULL OR expires_at > :now) "
            + "ORDER BY project_id, grant_scope";

    private static final RowMapper<SessionGrant> GRANT_ROW = (rs, n) -> new SessionGrant(rs.getLong("id"),
            AuthorId.of(rs.getString("author_id")), ProjectId.of(rs.getString("project_id")),
            Scope.valueOf(rs.getString("grant_scope")), AuthorId.of(rs.getString("granted_by")),
            UtcTime.read(rs, "granted_at"), UtcTime.read(rs, "expires_at"), UtcTime.read(rs, "revoked_at"),
            UtcTime.read(rs, "last_used_at"), rs.getString("note"), rs.getString("active_key"),
            rs.getLong("session_no"));
}
