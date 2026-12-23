// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** The current write directory and the directories that can still hold earlier uploads. */
@Repository
public class AttachmentLocationRepository {

    private final JdbcClient jdbc;

    public AttachmentLocationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public @Nullable String active() {
        List<String> selected = jdbc.sql(
                "SELECT storage_directory FROM upload_quota_gate WHERE id = 1 AND storage_directory IS NOT NULL")
                .query((rs, _) -> rs.getString(1)).list();
        return selected.isEmpty() ? null : selected.getFirst();
    }

    public List<String> registered() {
        return jdbc.sql("SELECT directory FROM attachment_location ORDER BY directory")
                .query((rs, _) -> rs.getString(1)).list();
    }

    /** Called while holding the upload quota row lock. A null directory restores the installation default. */
    public void select(String id, @Nullable String directory) {
        if (directory != null && jdbc.sql("SELECT id FROM attachment_location WHERE id = ?")
                .param(id).query(String.class).optional().isEmpty()) {
            jdbc.sql("INSERT INTO attachment_location (id, directory) VALUES (?, ?)")
                    .param(id).param(directory).update();
        }
        jdbc.sql("UPDATE upload_quota_gate SET storage_directory = ? WHERE id = 1")
                .param(directory).update();
    }
}
