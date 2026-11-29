// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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

    private final JdbcClient jdbc;

    public LedgerSessionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<LedgerSession> all() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM ledger_session ORDER BY author_id, session_no")
                .query(ROW).list();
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
