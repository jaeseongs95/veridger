// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.value.AuthorId;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** LedgerSession lifecycles, keyed by the exact author and its generation. */
@Repository
public class LedgerSessionRepository {

    private static final int IN_CHUNK_SIZE = 500;
    private static final String COLUMNS = "author_id, session_no, alias, use_yn, del_yn, history_after_id, opened_at";
    private static final RowMapper<LedgerSession> ROW = (rs, i) -> new LedgerSession(rs.getString("author_id"),
            rs.getLong("session_no"), rs.getString("alias"), LedgerSession.Flag.of("Y".equals(rs.getString("use_yn"))),
            LedgerSession.Flag.of("Y".equals(rs.getString("del_yn"))), rs.getLong("history_after_id"),
            UtcTime.read(rs, "opened_at"));

    /** The sessions of the admin list: the latest generation of each author, unless that generation is deleted. */
    private static final String LISTED = "FROM ledger_session s WHERE s.del_yn = 'N' "
            + "AND NOT EXISTS (SELECT 1 FROM ledger_session m WHERE m.author_id = s.author_id "
            + "AND m.session_no > s.session_no)";

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public LedgerSessionRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /** How many listed sessions an author host holds, in one row per host. */
    private record HostCount(String host, int total) {
    }

    public List<LedgerSession> all() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM ledger_session ORDER BY author_id, session_no")
                .query(ROW).list();
    }

    /**
     * The next {@code limit} listed sessions after {@code afterAuthor} in author order (a keyset page; {@code null} starts at the
     * first), narrowed by {@code filter}. Each author has one listed row, so the author is the key of the page. A live grant is one
     * that is not revoked and not expired at {@code now}.
     */
    public List<LedgerSession> listedPage(SessionFilter filter, Instant now, String afterAuthor, int limit) {
        if (filter.matchesNothing()) {
            return List.of();
        }
        StringBuilder statement = new StringBuilder("SELECT ").append(COLUMNS).append(' ').append(LISTED);
        if (afterAuthor != null) {
            statement.append(" AND s.author_id > :after");
        }
        appendNarrowing(statement, filter);
        statement.append(" ORDER BY s.author_id");
        JdbcClient.StatementSpec spec = jdbc.sql(sqlBuilder.applyLimit(statement.toString(), ":row_count"))
                .param("row_count", limit);
        if (afterAuthor != null) {
            spec = spec.param("after", afterAuthor);
        }
        return bindNarrowing(spec, filter, now).query(ROW).list();
    }

    /** How many listed sessions {@code filter} lets through (one aggregate over the whole list). */
    public int countListed(SessionFilter filter, Instant now) {
        if (filter.matchesNothing()) {
            return 0;
        }
        StringBuilder statement = new StringBuilder("SELECT COUNT(*) ").append(LISTED);
        appendNarrowing(statement, filter);
        return bindNarrowing(jdbc.sql(statement.toString()), filter, now).query(Integer.class).single();
    }

    /** The number of listed sessions of each host (the text before the colon of the author), by host name. */
    public Map<String, Integer> countListedByHost() {
        Map<String, Integer> counts = new TreeMap<>();
        for (HostCount row : jdbc.sql("SELECT h.host, COUNT(*) AS total FROM (SELECT "
                + "SUBSTRING(s.author_id FROM 1 FOR POSITION(':' IN s.author_id) - 1) AS host " + LISTED
                + " AND POSITION(':' IN s.author_id) > 1) h GROUP BY h.host")
                .query((rs, n) -> new HostCount(rs.getString("host"), rs.getInt("total"))).list()) {
            counts.put(row.host(), row.total());
        }
        return counts;
    }

    private static void appendNarrowing(StringBuilder statement, SessionFilter filter) {
        if (filter.search() != null) {
            statement.append(" AND (LOWER(s.author_id) LIKE LOWER(:search) ESCAPE '\\' ")
                    .append("OR LOWER(s.alias) LIKE LOWER(:search) ESCAPE '\\')");
        }
        if (filter.host() != null) {
            statement.append(" AND s.author_id LIKE :host ESCAPE '\\'");
        }
        if (filter.needsLiveGrant()) {
            statement.append(" AND EXISTS (SELECT 1 FROM session_grant g WHERE g.author_id = s.author_id ")
                    .append("AND g.revoked_at IS NULL AND (g.expires_at IS NULL OR g.expires_at > :now)");
            if (filter.projects() != null) {
                statement.append(" AND g.project_id IN (:projects)");
            }
            if (filter.grantScopes() != null) {
                statement.append(" AND g.grant_scope IN (:scopes)");
            }
            statement.append(')');
        }
    }

    private static JdbcClient.StatementSpec bindNarrowing(JdbcClient.StatementSpec spec, SessionFilter filter,
            Instant now) {
        JdbcClient.StatementSpec bound = spec;
        if (filter.search() != null) {
            bound = bound.param("search", LikePattern.contains(filter.search()));
        }
        if (filter.host() != null) {
            bound = bound.param("host", LikePattern.startsWith(filter.host() + ":"));
        }
        if (filter.needsLiveGrant()) {
            bound = bound.param("now", UtcTime.toDb(now));
        }
        if (filter.projects() != null) {
            bound = bound.param("projects", filter.projects());
        }
        if (filter.grantScopes() != null) {
            bound = bound.param("scopes", filter.grantScopes());
        }
        return bound;
    }

    public List<LedgerSession> findByAuthors(List<String> authors) {
        List<LedgerSession> result = new ArrayList<>();
        for (int start = 0; start < authors.size(); start += IN_CHUNK_SIZE) {
            List<String> batch = authors.subList(start, Math.min(start + IN_CHUNK_SIZE, authors.size()));
            result.addAll(jdbc.sql("SELECT " + COLUMNS + " FROM ledger_session WHERE author_id IN (:authors) "
                    + "ORDER BY author_id, session_no").param("authors", batch).query(ROW).list());
        }
        return result;
    }

    /**
     * Locks the first generation for session administration. That row stores the author-wide administration revision.
     * Callers use this before touching the authorization rows or owner-audit counters.
     */
    public LedgerSession lockLatest(AuthorId author) {
        boolean exists = jdbc.sql("SELECT author_id FROM ledger_session WHERE author_id = :author AND session_no = 1")
                .param("author", author.value()).query(String.class).list().contains(author.value());
        if (!exists) {
            return null;
        }
        jdbc.sql("UPDATE ledger_session SET admin_revision = admin_revision + 1 WHERE author_id = :author AND session_no = 1")
                .param("author", author.value()).update();
        List<LedgerSession> matching = jdbc.sql("SELECT " + COLUMNS + " FROM ledger_session s WHERE s.author_id = :author "
                + "AND s.session_no = (SELECT MAX(m.session_no) FROM ledger_session m WHERE m.author_id = :author)")
                .param("author", author.value()).query(ROW).list().stream()
                .filter(row -> Objects.equals(row.author(), author.value())).toList();
        return matching.isEmpty() ? null : matching.getFirst();
    }

    /**
     * Previous grants were closed before a new generation can start. Their history IDs are already committed and will
     * sort before all IDs written through the newly issued grants, even if the clock repeats a timestamp.
     */
    public void insert(AuthorId author, long number, String alias, boolean enabled, Instant openedAt) {
        jdbc.sql("INSERT INTO ledger_session (" + COLUMNS + ") "
                + "VALUES (:author, :number, :alias, :enabled, 'N', "
                + "CASE WHEN :number = 1 THEN 0 ELSE (SELECT COALESCE(MAX(id), 0) FROM history) END, :openedAt)")
                .param("author", author.value()).param("number", number)
                .param("alias", alias).param("enabled", enabled ? "Y" : "N").param("openedAt", UtcTime.toDb(openedAt))
                .update();
    }

    public void rename(LedgerSession session, String alias) {
        jdbc.sql("UPDATE ledger_session SET alias = :alias WHERE author_id = :author AND session_no = :number")
                .param("alias", alias).param("author", session.author()).param("number", session.number()).update();
    }

    public void end(LedgerSession session, boolean deleted) {
        jdbc.sql("UPDATE ledger_session SET use_yn = 'N', del_yn = :deleted "
                + "WHERE author_id = :author AND session_no = :number")
                .param("deleted", deleted ? "Y" : "N").param("author", session.author())
                .param("number", session.number()).update();
    }
}
