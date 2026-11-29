// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.value.AuthorId;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Session lifecycles, keyed by the exact author and its generation. */
@Repository
public class LedgerSessionRepository {

    public record Session(String author, long number, String alias, boolean enabled, boolean deleted, long historyAfterId,
            Instant openedAt) {
    }

    private static final String COLUMNS = "author_id, session_no, alias, use_yn, del_yn, history_after_id, opened_at";
    private static final RowMapper<Session> ROW = (rs, i) -> new Session(rs.getString("author_id"),
            rs.getLong("session_no"), rs.getString("alias"), "Y".equals(rs.getString("use_yn")),
            "Y".equals(rs.getString("del_yn")), rs.getLong("history_after_id"), UtcTime.read(rs, "opened_at"));

    private final JdbcClient jdbc;

    public LedgerSessionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Session> all() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM ledger_session ORDER BY author_id, session_no")
                .query(ROW).list();
    }

    /**
     * Locks the first generation for session administration. The lock remains on the same row across regrants.
     * Callers use this before touching the authorization rows or owner-audit counters.
     */
    public Optional<Session> lockLatest(AuthorId author) {
        boolean exists = jdbc.sql("SELECT author_id FROM ledger_session WHERE author_id = :author AND session_no = 1")
                .param("author", author.value()).query(String.class).list().contains(author.value());
        if (!exists) {
            return Optional.empty();
        }
        jdbc.sql("UPDATE ledger_session SET use_yn = use_yn WHERE author_id = :author AND session_no = 1")
                .param("author", author.value()).update();
        return jdbc.sql("SELECT " + COLUMNS + " FROM ledger_session s WHERE s.author_id = :author "
                + "AND s.session_no = (SELECT MAX(m.session_no) FROM ledger_session m WHERE m.author_id = :author)")
                .param("author", author.value()).query(ROW).list().stream()
                .filter(row -> row.author().equals(author.value())).findFirst();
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

    public void rename(Session session, String alias) {
        jdbc.sql("UPDATE ledger_session SET alias = :alias WHERE author_id = :author AND session_no = :number")
                .param("alias", alias).param("author", session.author()).param("number", session.number()).update();
    }

    public void end(Session session, boolean deleted) {
        jdbc.sql("UPDATE ledger_session SET use_yn = 'N', del_yn = :deleted "
                + "WHERE author_id = :author AND session_no = :number")
                .param("deleted", deleted ? "Y" : "N").param("author", session.author())
                .param("number", session.number()).update();
    }
}
