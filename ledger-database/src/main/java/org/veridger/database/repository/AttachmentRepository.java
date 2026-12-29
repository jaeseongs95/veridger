// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.value.AuthorId;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Immutable bundle records in {@code attachment}. */
@Repository
@RequiredArgsConstructor
public class AttachmentRepository {

    private static final RowMapper<Attachment> MAPPER = (rs, _) -> new Attachment(
            rs.getString("id"),
            AuthorId.of(rs.getString("created_by")),
            Objects.requireNonNull(UtcTime.read(rs, "created_at")));

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public void insert(Attachment attachment) {
        jdbc.sql("INSERT INTO attachment (id, created_by, created_at) VALUES (?, ?, ?)")
                .param(attachment.id())
                .param(attachment.createdBy().value())
                .param(UtcTime.toDb(attachment.createdAt()))
                .update();
    }

    public Optional<Attachment> findById(String id) {
        return jdbc.sql("SELECT id, created_by, created_at FROM attachment WHERE id = ?")
                .param(id).query(MAPPER).optional();
    }

    /** When each of the bundles was recorded, by id; an id without a bundle is left out. */
    public Map<String, Instant> createdTimes(Collection<String> ids) {
        Map<String, Instant> times = new HashMap<>();
        for (List<String> chunk : InLists.chunks(ids)) {
            jdbc.sql("SELECT id, created_at FROM attachment WHERE id IN (:ids)").param("ids", chunk)
                    .query(rs -> {
                        times.put(rs.getString("id"), Objects.requireNonNull(UtcTime.read(rs, "created_at")));
                    });
        }
        return times;
    }

    /**
     * The next {@code limit} bundle records after {@code afterId} in id order (a keyset page; an empty {@code afterId} starts at
     * the first). The id is the primary key, so a page reads only its own rows.
     */
    public List<Attachment> pageAfter(String afterId, int limit) {
        String statement = sql.applyLimit(
                "SELECT id, created_by, created_at FROM attachment WHERE id > :after ORDER BY id", ":row_count");
        return jdbc.sql(statement).param("after", afterId).param("row_count", limit).query(MAPPER).list();
    }

    public List<String> unreferencedIds() {
        return jdbc.sql("SELECT a.id FROM attachment a WHERE NOT EXISTS ("
                + "SELECT 1 FROM history h WHERE h.attachment_id = a.id) "
                + "AND NOT EXISTS (SELECT 1 FROM verification_evidence ve WHERE ve.attachment_id = a.id) "
                + "ORDER BY a.created_at, a.id")
                .query((rs, _) -> rs.getString(1)).list();
    }
}
