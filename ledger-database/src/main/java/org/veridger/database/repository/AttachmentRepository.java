// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Attachment;
import org.veridger.domain.value.AuthorId;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Immutable bundle records in {@code attachment}. */
@Repository
public class AttachmentRepository {

    private static final RowMapper<Attachment> MAPPER = (rs, rowNum) -> new Attachment(
            rs.getString("id"),
            AuthorId.of(rs.getString("created_by")),
            Objects.requireNonNull(UtcTime.read(rs, "created_at")));

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public AttachmentRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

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
                .query((rs, n) -> rs.getString(1)).list();
    }
}
