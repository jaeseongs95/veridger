// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.time.Instant;
import java.util.List;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;

/** Replay-prevention store for consumed OIDC JWT {@code jti} digests ({@code test_oidc_jti}). */
@Repository
public class OidcJtiRepository {

    public record JtiKey(String trustId, String jtiHash) {
    }

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public OidcJtiRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    /**
     * Records a {@code jti} digest for {@code trustId}; returns {@code false} if already consumed (replay).
     */
    public boolean consume(String trustId, String jtiHash, Instant expiresAt, Instant createdAt) {
        try {
            jdbc.sql("INSERT INTO test_oidc_jti (trust_id, jti_hash, expires_at, created_at) "
                    + "VALUES (:trustId, :jtiHash, :expiresAt, :createdAt)")
                    .param("trustId", trustId)
                    .param("jtiHash", jtiHash)
                    .param("expiresAt", UtcTime.toDb(expiresAt))
                    .param("createdAt", UtcTime.toDb(createdAt))
                    .update();
            return true;
        } catch (DuplicateKeyException replay) {
            return false;
        }
    }

    /** Deletes at most {@code batchSize} expired {@code jti} rows whose {@code expires_at < now}. */
    public int pruneExpired(Instant now, int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        String selectSql = sql.applyLimit("SELECT trust_id, jti_hash FROM test_oidc_jti "
                + "WHERE expires_at < :now ORDER BY expires_at ASC, trust_id ASC, jti_hash ASC", ":row_count");
        List<JtiKey> keys = jdbc.sql(selectSql)
                .param("now", UtcTime.toDb(now))
                .param("row_count", batchSize)
                .query((rs, n) -> new JtiKey(rs.getString("trust_id"), rs.getString("jti_hash")))
                .list();
        int deleted = 0;
        for (JtiKey key : keys) {
            deleted += jdbc.sql("DELETE FROM test_oidc_jti WHERE trust_id = :trustId AND jti_hash = :jtiHash")
                    .param("trustId", key.trustId())
                    .param("jtiHash", key.jtiHash())
                    .update();
        }
        return deleted;
    }
}
