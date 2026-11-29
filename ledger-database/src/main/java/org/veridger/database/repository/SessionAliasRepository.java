// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.HashMap;
import java.util.Map;
import org.veridger.domain.value.AuthorId;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Persistent display labels keyed by canonical session author. */
@Repository
public class SessionAliasRepository {

    private final JdbcClient jdbc;

    public SessionAliasRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, String> aliases() {
        return jdbc.sql("SELECT author_id, alias FROM session_alias").query(rs -> {
            Map<String, String> names = new HashMap<>();
            while (rs.next()) {
                names.put(rs.getString("author_id"), rs.getString("alias"));
            }
            return Map.copyOf(names);
        });
    }

    /** The caller holds the owner-audit counter lock for the remainder of the transaction. */
    public void save(AuthorId author, String alias) {
        int updated = jdbc.sql("UPDATE session_alias SET alias = :alias WHERE author_id = :author")
                .param("alias", alias).param("author", author.value()).update();
        if (updated == 0) {
            jdbc.sql("INSERT INTO session_alias (author_id, alias) VALUES (:author, :alias)")
                    .param("author", author.value()).param("alias", alias).update();
        }
    }
}
