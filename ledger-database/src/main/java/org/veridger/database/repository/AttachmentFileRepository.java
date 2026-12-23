// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.model.AttachmentFile;
import org.veridger.domain.value.Sha256;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;

/** Immutable file entries within a kept attachment bundle in {@code attachment_file}. */
@Repository
@Validated
public class AttachmentFileRepository {

    private static final RowMapper<AttachmentFile> MAPPER = (rs, _) -> new AttachmentFile(
            rs.getString("attachment_id"),
            rs.getInt("seq"),
            rs.getString("file_name"),
            rs.getString("media_type"),
            rs.getLong("size_bytes"),
            Sha256.of(rs.getString("content_sha256")));

    private final JdbcClient jdbc;

    public AttachmentFileRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(@Valid AttachmentFile file) {
        jdbc.sql("INSERT INTO attachment_file (attachment_id, seq, file_name, media_type, size_bytes, content_sha256) "
                + "VALUES (?, ?, ?, ?, ?, ?)")
                .param(file.attachmentId())
                .param(file.seq())
                .param(file.fileName())
                .param(file.mediaType())
                .param(file.sizeBytes())
                .param(file.contentSha256().hex())
                .update();
    }

    public List<AttachmentFile> ofAttachment(String attachmentId) {
        return jdbc.sql("SELECT attachment_id, seq, file_name, media_type, size_bytes, content_sha256 "
                + "FROM attachment_file WHERE attachment_id = ? ORDER BY seq")
                .param(attachmentId).query(MAPPER).list();
    }

    /** Batch-loads files for all non-blank {@code attachmentIds} ordered by {@code attachment_id, seq}. */
    public Map<String, List<AttachmentFile>> ofAttachments(
            @Nullable Collection<? extends @Nullable String> attachmentIds) {
        if (attachmentIds == null || attachmentIds.isEmpty()) {
            return Map.of();
        }
        Set<String> valid = new LinkedHashSet<>();
        for (String id : attachmentIds) {
            if (id != null && !id.isBlank()) {
                valid.add(id);
            }
        }
        if (valid.isEmpty()) {
            return Map.of();
        }
        Map<String, List<AttachmentFile>> grouped = new LinkedHashMap<>(valid.size());
        for (String id : valid) {
            grouped.put(id, new ArrayList<>());
        }
        for (List<String> chunk : InLists.chunks(valid)) {
            jdbc.sql("SELECT attachment_id, seq, file_name, media_type, size_bytes, content_sha256 "
                    + "FROM attachment_file WHERE attachment_id IN (:ids) ORDER BY attachment_id, seq")
                    .param("ids", chunk)
                    .query(MAPPER)
                    .list()
                    .forEach(file -> grouped.get(file.attachmentId()).add(file));
        }
        Map<String, List<AttachmentFile>> immutable = new LinkedHashMap<>(grouped.size());
        grouped.forEach((id, rows) -> immutable.put(id, List.copyOf(rows)));
        return Collections.unmodifiableMap(immutable);
    }

    public Optional<AttachmentFile> at(String attachmentId, int seq) {
        return jdbc.sql("SELECT attachment_id, seq, file_name, media_type, size_bytes, content_sha256 "
                + "FROM attachment_file WHERE attachment_id = ? AND seq = ?")
                .param(attachmentId).param(seq).query(MAPPER).optional();
    }

    /** The files of the bundles with {@code afterId < attachment_id <= uptoId}, in key order (a range of the primary key). */
    public List<AttachmentFile> inRange(String afterId, String uptoId) {
        return jdbc.sql("SELECT attachment_id, seq, file_name, media_type, size_bytes, content_sha256 FROM attachment_file "
                + "WHERE attachment_id > ? AND attachment_id <= ? ORDER BY attachment_id, seq")
                .param(afterId).param(uptoId).query(MAPPER).list();
    }

    /** The sum that the kept-bytes counter of the quota gate counts: a scan of every file, for the check that compares the two. */
    public long totalBytes() {
        return jdbc.sql("SELECT COALESCE(SUM(size_bytes), 0) FROM attachment_file")
                .query(Long.class).single();
    }
}
