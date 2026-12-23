// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.CiExchangeToken;

/** Plain ANSI SQL persistence for short-lived OIDC exchange tokens ({@code test_ci_exchange}). */
@Repository
@Validated
public class CiExchangeTokenRepository {

    private static final String COLUMNS = "id, trust_id, project_id, token_hash, allowed_scopes, "
            + "ci_subject, ci_ref, ci_commit, created_at, expires_at, revoked_at";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public CiExchangeTokenRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    public void insert(@Valid CiExchangeToken token) {
        jdbc.sql("INSERT INTO test_ci_exchange (" + COLUMNS + ") VALUES (:id, :trustId, :projectId, :tokenHash, "
                + ":allowedScopes, :ciSubject, :ciRef, :ciCommit, :createdAt, :expiresAt, :revokedAt)")
                .param("id", token.id())
                .param("trustId", token.trustId())
                .param("projectId", token.projectId())
                .param("tokenHash", token.tokenHash())
                .param("allowedScopes", token.allowedScopes())
                .param("ciSubject", token.ciSubject())
                .param("ciRef", token.ciRef(), Types.VARCHAR)
                .param("ciCommit", token.ciCommit(), Types.VARCHAR)
                .param("createdAt", UtcTime.toDb(token.createdAt()))
                .param("expiresAt", UtcTime.toDb(token.expiresAt()))
                .param("revokedAt", UtcTime.toDb(token.revokedAt()), Types.TIMESTAMP)
                .update();
    }

    public Optional<CiExchangeToken> findById(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_ci_exchange WHERE id = :id")
                .param("id", id)
                .query((rs, _) -> readRow(rs))
                .optional();
    }

    public Optional<CiExchangeToken> findByTokenHash(String tokenHash) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_ci_exchange WHERE token_hash = :hash")
                .param("hash", tokenHash)
                .query((rs, _) -> readRow(rs))
                .optional();
    }

    /** Immediately revokes every unrevoked short-lived exchange token minted from {@code trustId}. */
    public int revokeByTrustId(String trustId, Instant revokedAt) {
        // the end is never before the beginning: the clock may have been set back in between
        return jdbc.sql("UPDATE test_ci_exchange SET revoked_at = CASE WHEN created_at > :at THEN created_at ELSE :at END "
                + "WHERE trust_id = :trustId AND revoked_at IS NULL")
                .param("at", UtcTime.toDb(revokedAt))
                .param("trustId", trustId)
                .update();
    }

    /** Deletes at most {@code batchSize} expired or revoked exchange tokens before {@code cutoff}. */
    public int pruneExpired(Instant cutoff, int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        String selectSql = sql.applyLimit("SELECT id FROM test_ci_exchange "
                + "WHERE expires_at < :cutoff OR (revoked_at IS NOT NULL AND revoked_at < :cutoff) "
                + "ORDER BY expires_at ASC, id ASC", ":row_count");
        List<String> ids = jdbc.sql(selectSql)
                .param("cutoff", UtcTime.toDb(cutoff))
                .param("row_count", batchSize)
                .query((rs, _) -> rs.getString(1))
                .list();
        int deleted = 0;
        for (List<String> chunk : InLists.chunks(ids)) {
            deleted += jdbc.sql("DELETE FROM test_ci_exchange WHERE id IN (:ids)")
                    .param("ids", chunk)
                    .update();
        }
        return deleted;
    }

    private static CiExchangeToken readRow(ResultSet rs) throws SQLException {
        return new CiExchangeToken(
                rs.getString("id"),
                rs.getString("trust_id"),
                rs.getString("project_id"),
                rs.getString("token_hash"),
                rs.getString("allowed_scopes"),
                rs.getString("ci_subject"),
                rs.getString("ci_ref"),
                rs.getString("ci_commit"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "expires_at")),
                UtcTime.read(rs, "revoked_at"));
    }
}
