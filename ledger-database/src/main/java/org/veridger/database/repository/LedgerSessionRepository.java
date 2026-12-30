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
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.LedgerSession;
import org.veridger.domain.value.AuthorId;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** LedgerSession lifecycles, keyed by the exact author and its generation. */
@Repository
@RequiredArgsConstructor
public class LedgerSessionRepository {

    private static final String COLUMNS = "author_id, session_no, alias, use_yn, del_yn, history_after_id, opened_at";
    /** {@link #COLUMNS} qualified with the alias {@code s} of the session in the statement of a page. */
    private static final String COLUMNS_OF_S = "s.author_id, s.session_no, s.alias, s.use_yn, s.del_yn, s.history_after_id, "
            + "s.opened_at";
    private static final RowMapper<LedgerSession> ROW = (rs, _) -> new LedgerSession(rs.getString("author_id"),
            rs.getLong("session_no"), rs.getString("alias"), LedgerSession.Flag.of("Y".equals(rs.getString("use_yn"))),
            LedgerSession.Flag.of("Y".equals(rs.getString("del_yn"))), rs.getLong("history_after_id"),
            UtcTime.read(rs, "opened_at"));

    /** The sessions of the admin list: the latest generation of each author, unless that generation is deleted. */
    private static final String LATEST_KEPT = "WHERE s.del_yn = 'N' "
            + "AND NOT EXISTS (SELECT 1 FROM ledger_session m WHERE m.author_id = s.author_id "
            + "AND m.session_no > s.session_no)";
    private static final String LISTED = "FROM ledger_session s " + LATEST_KEPT;

    private final JdbcClient jdbc;
    private final SqlBuilder sqlBuilder;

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

    private static final String ALIAS_KEY = "LOWER(COALESCE(s.alias, s.author_id))";
    /*
     * The order of the latest use and the order of the earliest end need that value of every listed session before the first
     * page is known, so each joins the one aggregate it sorts by. The alias order needs none.
     */
    private static final String JOIN_LAST_USE = "LEFT JOIN (SELECT ug.author_id, ug.session_no, "
            + "MAX(ug.last_used_at) AS last_used FROM session_grant ug GROUP BY ug.author_id, ug.session_no) u "
            + "ON u.author_id = s.author_id AND u.session_no = s.session_no ";
    private static final String JOIN_EARLIEST_END = "LEFT JOIN (SELECT eg.author_id, MIN(eg.expires_at) AS earliest "
            + "FROM session_grant eg WHERE eg.revoked_at IS NULL AND eg.expires_at > :now GROUP BY eg.author_id) e "
            + "ON e.author_id = s.author_id ";
    /* What the list shows besides the row, read for the sessions of the page p only: the values of its own authors. */
    private static final String PAGE_LAST_USE = "(SELECT MAX(ug.last_used_at) FROM session_grant ug "
            + "WHERE ug.author_id = p.author_id AND ug.session_no = p.session_no)";
    private static final String PAGE_EARLIEST_END = "(SELECT MIN(eg.expires_at) FROM session_grant eg "
            + "WHERE eg.author_id = p.author_id AND eg.revoked_at IS NULL AND eg.expires_at > :now)";
    /* How the statement of a page begins: the columns of the page p, whose rows the rest of the statement selects. */
    private static final String PAGE_SELECT = "SELECT p.author_id, p.session_no, p.alias, p.use_yn, p.del_yn, "
            + "p.history_after_id, p.opened_at, p.alias_key, ";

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
        StringBuilder page = new StringBuilder("SELECT ").append(COLUMNS_OF_S).append(", ").append(ALIAS_KEY)
                .append(" AS alias_key").append(sortValue(sort)).append(' ').append("FROM ledger_session s ")
                .append(sortJoin(sort)).append(LATEST_KEPT);
        appendNarrowing(page, filter);
        if (after != null) {
            page.append(" AND ").append(keysetAfter(sort, after));
        }
        page.append(" ORDER BY ").append(order(sort));
        String statement = sqlBuilder.wrapLateralLimit(pageSelect(sort), page.toString(), ":row_count", pageClose(sort));
        JdbcClient.StatementSpec spec = jdbc.sql(statement)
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

    /** The order of the page: a value first, sessions without one after every session with one, then the author. */
    private static String order(SessionSort sort) {
        return switch (sort) {
            case ALIAS -> ALIAS_KEY + ", s.author_id";
            case RECENT -> "CASE WHEN u.last_used IS NULL THEN 1 ELSE 0 END, u.last_used DESC, s.author_id";
            case EXPIRY -> "CASE WHEN e.earliest IS NULL THEN 1 ELSE 0 END, e.earliest, s.author_id";
        };
    }

    /** The value {@code sort} orders by besides the alias, as one more column of the page. */
    private static String sortValue(SessionSort sort) {
        return switch (sort) {
            case ALIAS -> "";
            case RECENT -> ", u.last_used AS order_value";
            case EXPIRY -> ", e.earliest AS order_value";
        };
    }

    /** The aggregate that {@code sort} orders by. */
    private static String sortJoin(SessionSort sort) {
        return switch (sort) {
            case ALIAS -> "";
            case RECENT -> JOIN_LAST_USE;
            case EXPIRY -> JOIN_EARLIEST_END;
        };
    }

    /** What the statement reads of the page p; the value {@code sort} orders by is in the page already. */
    private static String pageSelect(SessionSort sort) {
        return switch (sort) {
            case ALIAS -> PAGE_SELECT + PAGE_LAST_USE + " AS last_used, " + PAGE_EARLIEST_END + " AS earliest FROM (";
            case RECENT -> PAGE_SELECT + "p.order_value AS last_used, " + PAGE_EARLIEST_END + " AS earliest FROM (";
            case EXPIRY -> PAGE_SELECT + PAGE_LAST_USE + " AS last_used, p.order_value AS earliest FROM (";
        };
    }

    /** Closes the page p and orders its rows by {@link #order} over its columns. */
    private static String pageClose(SessionSort sort) {
        return switch (sort) {
            case ALIAS -> ") p ORDER BY p.alias_key, p.author_id";
            case RECENT -> ") p ORDER BY CASE WHEN p.order_value IS NULL THEN 1 ELSE 0 END, p.order_value DESC, p.author_id";
            case EXPIRY -> ") p ORDER BY CASE WHEN p.order_value IS NULL THEN 1 ELSE 0 END, p.order_value, p.author_id";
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
            return listed("COUNT(*)", chunks.getFirst(), now).query(Integer.class).single();
        }
        Set<String> matchedAuthors = new HashSet<>();
        for (SessionFilter chunk : chunks) {
            matchedAuthors.addAll(listed("s.author_id", chunk, now).query((rs, _) -> rs.getString(1)).list());
        }
        return matchedAuthors.size();
    }

    /** What {@code selected} tells of the listed sessions that {@code filter} lets through, by the conditions of the list. */
    private JdbcClient.StatementSpec listed(String selected, SessionFilter filter, Instant now) {
        StringBuilder statement = new StringBuilder("SELECT ").append(selected).append(' ').append(LISTED);
        appendNarrowing(statement, filter);
        return narrowed(statement.toString(), filter, now);
    }

    private JdbcClient.StatementSpec narrowed(String sql, SessionFilter filter, Instant now) {
        return bindNarrowing(jdbc.sql(sql).param("now", UtcTime.toDb(now)), filter, now);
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

    private static List<String> hosts(SessionFilter filter) {
        List<String> hosts = filter.hosts();
        return hosts == null ? List.of() : hosts;
    }

    private static void appendNarrowing(StringBuilder statement, SessionFilter filter) {
        if (filter.search() != null) {
            statement.append(" AND (LOWER(s.author_id) LIKE LOWER(:search) ESCAPE '\\' ")
                    .append("OR LOWER(s.alias) LIKE LOWER(:search) ESCAPE '\\')");
        }
        List<String> hosts = hosts(filter);
        if (!hosts.isEmpty()) {
            statement.append(" AND (");
            for (int i = 0; i < hosts.size(); i++) {
                statement.append(i == 0 ? "" : " OR ").append("s.author_id LIKE :host").append(i).append(" ESCAPE '\\'");
            }
            statement.append(')');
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
        List<String> hosts = hosts(filter);
        for (int i = 0; i < hosts.size(); i++) {
            bound = bound.param("host" + i, LikePattern.startsWith(hosts.get(i) + ":"));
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
