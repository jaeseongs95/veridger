// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;

/** Replay-prevention store for consumed OIDC JWT {@code jti} digests ({@code test_oidc_jti}). */
@Repository
public class OidcJtiRepository {

    private static final int DELETE_BATCH_SIZE = 500;

    private static final List<String> JTI_COLUMNS = List.of("trust_id", "jti_hash", "expires_at", "created_at");

    /** The primary key of {@code test_oidc_jti}, its only unique key. */
    private static final List<String> JTI_KEY = List.of("trust_id", "jti_hash");

    public record JtiKey(String trustId, String jtiHash) {
    }

    private final JdbcClient jdbc;
    private final JdbcTemplate batchJdbc;
    private final SqlBuilder sql;

    public OidcJtiRepository(JdbcClient jdbc, JdbcTemplate batchJdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.batchJdbc = batchJdbc;
        this.sql = sql;
    }

    /**
     * Records a {@code jti} digest for {@code trustId}; returns {@code false} if already consumed (replay).
     */
    public boolean consume(String trustId, String jtiHash, Instant expiresAt, Instant createdAt) {
        return sql.generateInsertUnlessKey("test_oidc_jti", JTI_COLUMNS, JTI_KEY).insert(statement -> jdbc.sql(statement)
                .param("trust_id", trustId)
                .param("jti_hash", jtiHash)
                .param("expires_at", UtcTime.toDb(expiresAt))
                .param("created_at", UtcTime.toDb(createdAt))
                .update());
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
        if (keys.isEmpty()) {
            return 0;
        }
        int[][] counts = batchJdbc.batchUpdate(
                "DELETE FROM test_oidc_jti WHERE trust_id = ? AND jti_hash = ?",
                keys, DELETE_BATCH_SIZE, (ps, key) -> {
                    ps.setString(1, key.trustId());
                    ps.setString(2, key.jtiHash());
                });
        int deleted = 0;
        for (int[] batch : counts) {
            for (int n : batch) {
                if (n > 0) {
                    deleted += n;
                } else if (n == Statement.SUCCESS_NO_INFO) {
                    deleted++;
                }
            }
        }
        return deleted;
    }
}
