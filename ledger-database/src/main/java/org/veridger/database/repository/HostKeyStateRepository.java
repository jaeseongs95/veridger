// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.HostKey;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reads and closes the host keys as plain ANSI statements. A key is never deleted: closing sets {@code revoked_at} and
 * frees both unique keys ({@code revoked:<id>}), so the label can be given to another key and the same key can be
 * registered again later.
 */
@Repository
public class HostKeyStateRepository {

    private static final String COLUMNS = "id, label, public_key, fingerprint, registered_by, registered_at, "
            + "revoked_at, note, label_key, fingerprint_key";

    private final JdbcClient jdbc;

    public HostKeyStateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The live key with this fingerprint, if any. This is the read of every attested call: it is not locked, the
     * fingerprint column is under a unique constraint, and a revoked key is not found.
     */
    public Optional<HostKey> findLiveByFingerprint(String fingerprint) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM host_key WHERE fingerprint_key = :fingerprint AND revoked_at IS NULL")
                .param("fingerprint", fingerprint)
                .query((rs, _) -> read(rs))
                .list().stream().findFirst();
    }

    /** The live key with this label, if any. */
    public Optional<HostKey> findLiveByLabel(String label) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM host_key WHERE label_key = :label AND revoked_at IS NULL")
                .param("label", label)
                .query((rs, _) -> read(rs))
                .list().stream().findFirst();
    }

    /** Every live key, by label: what {@code host-key-list} shows. */
    public List<HostKey> findAllLive() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM host_key WHERE revoked_at IS NULL ORDER BY label, id")
                .query((rs, _) -> read(rs))
                .list();
    }

    /** Every key row, the live ones and the closed ones, oldest first. */
    public List<HostKey> findAll() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM host_key ORDER BY id")
                .query((rs, _) -> read(rs))
                .list();
    }

    /** Closes one live key; false when it is already closed or does not exist. */
    public boolean close(long id, Instant now) {
        // the end is never before the beginning: the clock may have been set back in between
        return jdbc.sql("UPDATE host_key SET revoked_at = CASE WHEN registered_at > :now THEN registered_at ELSE :now END, "
                + "label_key = :closed, fingerprint_key = :closed "
                + "WHERE id = :id AND revoked_at IS NULL")
                .param("now", UtcTime.toDb(now))
                .param("closed", HostKey.closedKey(id))
                .param("id", id)
                .update() == 1;
    }

    private static HostKey read(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new HostKey(rs.getLong("id"), rs.getString("label"), rs.getString("public_key"),
                rs.getString("fingerprint"), rs.getString("registered_by"), UtcTime.readPresent(rs, "registered_at"),
                UtcTime.read(rs, "revoked_at"), rs.getString("note"), rs.getString("label_key"),
                rs.getString("fingerprint_key"));
    }
}
