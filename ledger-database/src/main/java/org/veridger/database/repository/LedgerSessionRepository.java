// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.value.AuthorId;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** LedgerSession lifecycles, keyed by the exact author and its generation. */
@Repository
public class LedgerSessionRepository {

    private static final String COLUMNS = "author_id, session_no, alias, use_yn, del_yn, history_after_id, opened_at";
    private static final RowMapper<LedgerSession> ROW = (rs, _) -> new LedgerSession(rs.getString("author_id"),
            rs.getLong("session_no"), rs.getString("alias"), LedgerSession.Flag.of("Y".equals(rs.getString("use_yn"))),
            LedgerSession.Flag.of("Y".equals(rs.getString("del_yn"))), rs.getLong("history_after_id"),
            UtcTime.read(rs, "opened_at"));

    /** The sessions of the admin list: the latest generation of each author, unless that generation is deleted. */
    private static final String LISTED = "FROM ledger_session s WHERE s.del_yn = 'N' "
            + "AND NOT EXISTS (SELECT 1 FROM ledger_session m WHERE m.author_id = s.author_id "
            + "AND m.session_no > s.session_no)";
    private static final String LIVE_GRANT_BASE = "SELECT 1 FROM session_grant l WHERE l.author_id = s.author_id "
            + "AND l.revoked_at IS NULL AND (l.expires_at IS NULL OR l.expires_at > :now)";
    private static final String COUNT_SCALARS =
            " AND (CAST(:search AS VARCHAR) IS NULL OR LOWER(s.author_id) LIKE LOWER(:search) ESCAPE '\\' "
                    + "OR LOWER(s.alias) LIKE LOWER(:search) ESCAPE '\\')"
                    + " AND (CAST(:host AS VARCHAR) IS NULL OR s.author_id LIKE :host ESCAPE '\\')"
                    + " AND (CAST(:statusMode AS VARCHAR) = 'ALL'"
                    + " OR (CAST(:statusMode AS VARCHAR) = 'GRANTED' AND EXISTS (" + LIVE_GRANT_BASE + "))"
                    + " OR (CAST(:statusMode AS VARCHAR) = 'NONE' AND NOT EXISTS (" + LIVE_GRANT_BASE + "))"
                    + " OR (CAST(:statusMode AS VARCHAR) = 'EXPIRING' AND EXISTS (" + LIVE_GRANT_BASE
                    + " AND l.expires_at <= :soon)))"
                    + " AND (CAST(:author AS VARCHAR) IS NULL OR s.author_id = :author)";
    private static final String GRANT_FILTER_BASE =
            " AND EXISTS (SELECT 1 FROM session_grant g WHERE g.author_id = s.author_id "
                    + "AND g.revoked_at IS NULL AND (g.expires_at IS NULL OR g.expires_at > :now)";
    private static final String COUNT_SINGLE_BASE = "SELECT COUNT(*) " + LISTED + COUNT_SCALARS;
    private static final String COUNT_SINGLE_PROJECTS =
            "SELECT COUNT(*) " + LISTED + GRANT_FILTER_BASE + " AND g.project_id IN (:projects))" + COUNT_SCALARS;
    private static final String COUNT_SINGLE_SCOPES =
            "SELECT COUNT(*) " + LISTED + GRANT_FILTER_BASE + " AND g.grant_scope IN (:scopes))" + COUNT_SCALARS;
    private static final String COUNT_SINGLE_PROJECTS_SCOPES =
            "SELECT COUNT(*) " + LISTED + GRANT_FILTER_BASE
                    + " AND g.project_id IN (:projects) AND g.grant_scope IN (:scopes))" + COUNT_SCALARS;
    private static final String COUNT_AUTHORS_BASE = "SELECT s.author_id " + LISTED + COUNT_SCALARS;
    private static final String COUNT_AUTHORS_PROJECTS =
            "SELECT s.author_id " + LISTED + GRANT_FILTER_BASE + " AND g.project_id IN (:projects))" + COUNT_SCALARS;
    private static final String COUNT_AUTHORS_SCOPES =
            "SELECT s.author_id " + LISTED + GRANT_FILTER_BASE + " AND g.grant_scope IN (:scopes))" + COUNT_SCALARS;
    private static final String COUNT_AUTHORS_PROJECTS_SCOPES =
            "SELECT s.author_id " + LISTED + GRANT_FILTER_BASE
                    + " AND g.project_id IN (:projects) AND g.grant_scope IN (:scopes))" + COUNT_SCALARS;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

    public LedgerSessionRepository(JdbcClient jdbc, SqlBuilder sqlBuilder) {
        this.jdbc = jdbc;
        this.sqlBuilder = sqlBuilder;
    }

    /** How many listed sessions an author host holds, in one row per host. */
    private record HostCount(String host, int total) {
    }

    /**
     * A listed session with what the list shows and sorts it by besides its row.
     *
     * @param session        the latest generation of the session
     * @param lastUsedAt     the latest use of a grant of that generation, null when none was used
     * @param earliestExpiry the earliest end of a live grant of the session, null when no live grant ends
     * @param aliasKey       what the alias order compares, as the database computes it: the alias in lower case, or the
     *                       author in lower case where there is no alias
     */
    public record ListedSession(LedgerSession session, @Nullable Instant lastUsedAt, @Nullable Instant earliestExpiry,
            String aliasKey) {

        /** The place of this session in {@code sort}, for the keyset page that follows it. */
        public SessionKey keyIn(SessionSort sort) {
            return switch (sort) {
                case ALIAS -> new SessionKey(aliasKey(), null, session.author());
                case RECENT -> new SessionKey(null, lastUsedAt, session.author());
                case EXPIRY -> new SessionKey(null, earliestExpiry, session.author());
            };
        }
    }

    /**
     * The place a keyset page starts after: the value of the order ({@code text} for the alias order, {@code time} for the
     * others, null for a session without a value) and the author.
     */
    public record SessionKey(@Nullable String text, @Nullable Instant time, String author) {
    }

    /** The latest use of a grant of each generation, and the earliest end of a live grant of each author. */
    private static final String AGGREGATES = "FROM ledger_session s "
            + "LEFT JOIN (SELECT ug.author_id, ug.session_no, MAX(ug.last_used_at) AS last_used FROM session_grant ug "
            + "GROUP BY ug.author_id, ug.session_no) u ON u.author_id = s.author_id AND u.session_no = s.session_no "
            + "LEFT JOIN (SELECT eg.author_id, MIN(eg.expires_at) AS earliest FROM session_grant eg "
            + "WHERE eg.revoked_at IS NULL AND eg.expires_at > :now GROUP BY eg.author_id) e ON e.author_id = s.author_id "
            + "WHERE s.del_yn = 'N' AND NOT EXISTS (SELECT 1 FROM ledger_session m WHERE m.author_id = s.author_id "
            + "AND m.session_no > s.session_no)";
    private static final String ALIAS_KEY = "LOWER(COALESCE(s.alias, s.author_id))";

    /**
     * The next {@code limit} listed sessions after {@code after} in the order {@code sort} (a keyset page; {@code null} starts
     * at the first), narrowed by {@code filter}. Each author has one listed row and every order ends with the author, so the
     * place of a session is its value of the order and its author. A live grant is one that is not revoked and not expired at
     * {@code now}.
     */
    public List<ListedSession> listedPage(SessionFilter filter, Instant now, SessionSort sort,
            @Nullable SessionKey after, int limit) {
        if (filter.matchesNothing() || limit <= 0) {
            return List.of();
        }
        return List.copyOf(InLists.firstRows(filterChunks(filter), chunk -> listedPageSingle(chunk, now, sort, after, limit),
                row -> row.session().author(), listedComparator(sort), limit));
    }

    private List<ListedSession> listedPageSingle(SessionFilter filter, Instant now, SessionSort sort,
            @Nullable SessionKey after, int limit) {
        StringBuilder statement = new StringBuilder("SELECT ").append(prefixed())
                .append(", u.last_used, e.earliest, ").append(ALIAS_KEY).append(" AS alias_key ").append(AGGREGATES);
        appendNarrowing(statement, filter);
        if (after != null) {
            statement.append(" AND ").append(keysetAfter(sort, after));
        }
        statement.append(" ORDER BY ").append(order(sort));
        JdbcClient.StatementSpec spec = jdbc.sql(sqlBuilder.applyLimit(statement.toString(), ":row_count"))
                .param("row_count", limit).param("now", UtcTime.toDb(now));
        if (after != null) {
            spec = spec.param("after_author", after.author());
            if (sort == SessionSort.ALIAS) {
                spec = spec.param("after_text", after.text());
            } else if (after.time() != null) {
                spec = spec.param("after_time", UtcTime.toDb(after.time()));
            }
        }
        return bindNarrowing(spec, filter, now).query((rs, i) -> new ListedSession(ROW.mapRow(rs, i),
                UtcTime.read(rs, "last_used"), UtcTime.read(rs, "earliest"), rs.getString("alias_key"))).list();
    }

    private static Comparator<ListedSession> listedComparator(SessionSort sort) {
        return switch (sort) {
            case ALIAS -> Comparator.comparing(ListedSession::aliasKey)
                    .thenComparing(row -> row.session().author());
            case RECENT -> Comparator
                    .comparing((ListedSession row) -> row.lastUsedAt() == null ? 1 : 0)
                    .thenComparing(ListedSession::lastUsedAt, Comparator.nullsLast(Comparator.reverseOrder()))
                    .thenComparing(row -> row.session().author());
            case EXPIRY -> Comparator
                    .comparing((ListedSession row) -> row.earliestExpiry() == null ? 1 : 0)
                    .thenComparing(ListedSession::earliestExpiry, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(row -> row.session().author());
        };
    }

    private static List<SessionFilter> filterChunks(SessionFilter filter) {
        List<String> projects = filter.projects();
        List<String> grantScopes = filter.grantScopes();
        List<List<String>> projectChunks = projects == null ? List.of() : InLists.chunks(projects);
        List<List<String>> scopeChunks = grantScopes == null ? List.of() : InLists.chunks(grantScopes);
        if (projectChunks.isEmpty() && scopeChunks.isEmpty()) {
            return List.of(filter);
        }
        if (scopeChunks.isEmpty()) {
            return projectChunks.stream().map(filter::withProjects).toList();
        }
        if (projectChunks.isEmpty()) {
            return scopeChunks.stream().map(filter::withGrantScopes).toList();
        }
        List<SessionFilter> combined = new ArrayList<>();
        for (List<String> projectChunk : projectChunks) {
            for (List<String> scopeChunk : scopeChunks) {
                combined.add(filter.withProjects(projectChunk).withGrantScopes(scopeChunk));
            }
        }
        return combined;
    }

    private static String prefixed() {
        StringBuilder columns = new StringBuilder();
        for (String column : COLUMNS.split(", ")) {
            columns.append(columns.isEmpty() ? "" : ", ").append("s.").append(column);
        }
        return columns.toString();
    }

    /** The order of the page: a value first, sessions without one after every session with one, then the author. */
    private static String order(SessionSort sort) {
        return switch (sort) {
            case ALIAS -> ALIAS_KEY + ", s.author_id";
            case RECENT -> "CASE WHEN u.last_used IS NULL THEN 1 ELSE 0 END, u.last_used DESC, s.author_id";
            case EXPIRY -> "CASE WHEN e.earliest IS NULL THEN 1 ELSE 0 END, e.earliest, s.author_id";
        };
    }

    /** The sessions that come after {@code after} in the order of {@code sort}. */
    private static String keysetAfter(SessionSort sort, SessionKey after) {
        if (sort == SessionSort.ALIAS) {
            return "(" + ALIAS_KEY + " > :after_text OR (" + ALIAS_KEY + " = :after_text AND s.author_id > :after_author))";
        }
        String value = sort == SessionSort.RECENT ? "u.last_used" : "e.earliest";
        if (after.time() == null) {
            return "(" + value + " IS NULL AND s.author_id > :after_author)";
        }
        String later = sort == SessionSort.RECENT ? " < " : " > ";
        return "(" + value + " IS NULL OR " + value + later + ":after_time OR (" + value
                + " = :after_time AND s.author_id > :after_author))";
    }

    /** How many listed sessions {@code filter} lets through (one aggregate over the whole list). */
    public int countListed(SessionFilter filter, Instant now) {
        if (filter.matchesNothing()) {
            return 0;
        }
        List<SessionFilter> chunks = filterChunks(filter);
        if (chunks.size() == 1) {
            SessionFilter chunk = chunks.getFirst();
            String sql = switch (grantMask(chunk)) {
                case 0 -> COUNT_SINGLE_BASE;
                case 1 -> COUNT_SINGLE_PROJECTS;
                case 2 -> COUNT_SINGLE_SCOPES;
                case 3 -> COUNT_SINGLE_PROJECTS_SCOPES;
                default -> throw new IllegalStateException("unreachable grant mask");
            };
            return bindCountNarrowing(jdbc.sql(sql), chunk, now).query(Integer.class).single();
        }
        Set<String> matchedAuthors = new HashSet<>();
        for (SessionFilter chunk : chunks) {
            String sql = switch (grantMask(chunk)) {
                case 0 -> COUNT_AUTHORS_BASE;
                case 1 -> COUNT_AUTHORS_PROJECTS;
                case 2 -> COUNT_AUTHORS_SCOPES;
                case 3 -> COUNT_AUTHORS_PROJECTS_SCOPES;
                default -> throw new IllegalStateException("unreachable grant mask");
            };
            matchedAuthors.addAll(bindCountNarrowing(jdbc.sql(sql), chunk, now)
                    .query((rs, _) -> rs.getString(1)).list());
        }
        return matchedAuthors.size();
    }

    private static int grantMask(SessionFilter filter) {
        return (filter.projects() == null ? 0 : 1) | (filter.grantScopes() == null ? 0 : 2);
    }

    private static JdbcClient.StatementSpec bindCountNarrowing(JdbcClient.StatementSpec spec, SessionFilter filter,
            Instant now) {
        String statusMode = filter.status() == null || filter.status() == SessionStatus.ANY ? "ALL"
                : filter.status().name();
        String search = filter.search();
        String host = filter.host();
        JdbcClient.StatementSpec bound = spec
                .param("search", search == null ? null : LikePattern.contains(search), Types.VARCHAR)
                .param("host", host == null ? null : LikePattern.startsWith(host + ":"), Types.VARCHAR)
                .param("statusMode", statusMode, Types.VARCHAR)
                .param("now", UtcTime.toDb(now), Types.TIMESTAMP)
                .param("soon", UtcTime.toDb(now.plus(SessionStatus.EXPIRING_WINDOW)),
                        Types.TIMESTAMP)
                .param("author", filter.author(), Types.VARCHAR);
        if (filter.projects() != null) {
            bound = bound.param("projects", filter.projects());
        }
        if (filter.grantScopes() != null) {
            bound = bound.param("scopes", filter.grantScopes());
        }
        return bound;
    }

    /** The number of listed sessions of each host (the text before the colon of the author), by host name. */
    public Map<String, Integer> countListedByHost() {
        Map<String, Integer> counts = new TreeMap<>();
        for (HostCount row : jdbc.sql("SELECT h.host, COUNT(*) AS total FROM (SELECT "
                + "SUBSTRING(s.author_id FROM 1 FOR POSITION(':' IN s.author_id) - 1) AS host " + LISTED
                + " AND POSITION(':' IN s.author_id) > 1) h GROUP BY h.host")
                .query((rs, _) -> new HostCount(rs.getString("host"), rs.getInt("total"))).list()) {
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
        appendStatus(statement, filter.status());
        if (filter.author() != null) {
            statement.append(" AND s.author_id = :author");
        }
    }

    private static void appendStatus(StringBuilder statement, @Nullable SessionStatus status) {
        String live = "SELECT 1 FROM session_grant l WHERE l.author_id = s.author_id AND l.revoked_at IS NULL "
                + "AND (l.expires_at IS NULL OR l.expires_at > :now)";
        if (status == SessionStatus.GRANTED) {
            statement.append(" AND EXISTS (").append(live).append(')');
        } else if (status == SessionStatus.NONE) {
            statement.append(" AND NOT EXISTS (").append(live).append(')');
        } else if (status == SessionStatus.EXPIRING) {
            statement.append(" AND EXISTS (").append(live).append(" AND l.expires_at <= :soon)");
        }
    }

    /** Binds the narrowing where the statement has bound {@code now} already. */
    private static JdbcClient.StatementSpec bindNarrowing(JdbcClient.StatementSpec spec, SessionFilter filter,
            Instant now) {
        JdbcClient.StatementSpec bound = spec;
        String search = filter.search();
        if (search != null) {
            bound = bound.param("search", LikePattern.contains(search));
        }
        String host = filter.host();
        if (host != null) {
            bound = bound.param("host", LikePattern.startsWith(host + ":"));
        }
        if (filter.status() == SessionStatus.EXPIRING) {
            bound = bound.param("soon", UtcTime.toDb(now.plus(SessionStatus.EXPIRING_WINDOW)));
        }
        if (filter.author() != null) {
            bound = bound.param("author", filter.author());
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
        for (List<String> batch : InLists.chunks(authors)) {
            result.addAll(jdbc.sql("SELECT " + COLUMNS + " FROM ledger_session WHERE author_id IN (:authors) "
                    + "ORDER BY author_id, session_no").param("authors", batch).query(ROW).list());
        }
        return result;
    }

    /**
     * Locks the first generation for session administration. That row stores the author-wide administration revision.
     * Callers use this before touching the authorization rows or owner-audit counters.
     */
    public @Nullable LedgerSession lockLatest(AuthorId author) {
        boolean exists = jdbc.sql("SELECT author_id FROM ledger_session WHERE author_id = :author AND session_no = 1")
                .param("author", author.value()).query(String.class).list().contains(author.value());
        if (!exists) {
            return null;
        }
        jdbc.sql("UPDATE ledger_session SET admin_revision = admin_revision + 1 WHERE author_id = :author AND session_no = 1")
                .param("author", author.value()).update();
        List<LedgerSession> matching = jdbc.sql("SELECT " + COLUMNS + " FROM ledger_session s WHERE s.author_id = :author "
                + "AND s.session_no = (SELECT MAX(m.session_no) FROM ledger_session m WHERE m.author_id = :author)")
                .param("author", author.value()).query(ROW).list();
        return matching.isEmpty() ? null : matching.getFirst();
    }

    /**
     * Previous grants were closed before a new generation can start. Their history IDs are already committed and will
     * sort before all IDs written through the newly issued grants, even if the clock repeats a timestamp.
     */
    public void insert(AuthorId author, long number, @Nullable String alias, boolean enabled, @Nullable Instant openedAt) {
        jdbc.sql("INSERT INTO ledger_session (" + COLUMNS + ") "
                + "VALUES (:author, :number, :alias, :enabled, 'N', "
                + "CASE WHEN :number = 1 THEN 0 ELSE (SELECT COALESCE(MAX(id), 0) FROM history) END, :openedAt)")
                .param("author", author.value()).param("number", number)
                .param("alias", alias).param("enabled", enabled ? "Y" : "N")
                .param("openedAt", UtcTime.toDb(openedAt), Types.TIMESTAMP)
                .update();
    }

    public void rename(LedgerSession session, @Nullable String alias) {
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
