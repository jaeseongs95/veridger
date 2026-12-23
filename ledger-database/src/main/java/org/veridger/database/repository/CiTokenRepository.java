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
import org.veridger.domain.model.CiToken;

/** Plain ANSI SQL persistence for project-scoped CI upload tokens ({@code test_ci_token}). */
@Repository
@Validated
public class CiTokenRepository {

    private static final String COLUMNS = "id, project_id, milestone_id, label, token_prefix, token_hash, "
            + "allowed_scope, created_by, created_at, expires_at, last_used_at, revoked_at, revoked_by";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public CiTokenRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    public void insert(@Valid CiToken token) {
        jdbc.sql("INSERT INTO test_ci_token (" + COLUMNS + ") VALUES (:id, :projectId, :milestoneId, :label, "
                + ":tokenPrefix, :tokenHash, :allowedScope, :createdBy, :createdAt, :expiresAt, :lastUsedAt, "
                + ":revokedAt, :revokedBy)")
                .param("id", token.id())
                .param("projectId", token.projectId())
                .param("milestoneId", token.milestoneId(), Types.VARCHAR)
                .param("label", token.label())
                .param("tokenPrefix", token.tokenPrefix())
                .param("tokenHash", token.tokenHash())
                .param("allowedScope", token.allowedScope())
                .param("createdBy", token.createdBy())
                .param("createdAt", UtcTime.toDb(token.createdAt()))
                .param("expiresAt", UtcTime.toDb(token.expiresAt()))
                .param("lastUsedAt", UtcTime.toDb(token.lastUsedAt()), Types.TIMESTAMP)
                .param("revokedAt", UtcTime.toDb(token.revokedAt()), Types.TIMESTAMP)
                .param("revokedBy", token.revokedBy(), Types.VARCHAR)
                .update();
    }

    public Optional<CiToken> findById(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_ci_token WHERE id = :id")
                .param("id", id)
                .query((rs, _) -> readRow(rs))
                .optional();
    }

    public Optional<CiToken> findByTokenHash(String tokenHash) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_ci_token WHERE token_hash = :hash")
                .param("hash", tokenHash)
                .query((rs, _) -> readRow(rs))
                .optional();
    }

    public List<CiToken> listByProject(String projectId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_ci_token WHERE project_id = :projectId "
                + "ORDER BY created_at DESC, id")
                .param("projectId", projectId)
                .query((rs, _) -> readRow(rs))
                .list();
    }

    public List<CiToken> listAll(int limit) {
        return jdbc.sql(sql.applyLimit("SELECT " + COLUMNS + " FROM test_ci_token ORDER BY created_at DESC, id ASC",
                ":row_count"))
                .param("row_count", limit)
                .query((rs, _) -> readRow(rs))
                .list();
    }

    public boolean touchLastUsed(String id, Instant now) {
        return jdbc.sql("UPDATE test_ci_token SET last_used_at = :now "
                + "WHERE id = :id AND revoked_at IS NULL AND expires_at > :now")
                .param("now", UtcTime.toDb(now))
                .param("id", id)
                .update() == 1;
    }

    public boolean revoke(String id, Instant revokedAt, String revokedBy) {
        // the end is never before the beginning: the clock may have been set back in between
        return jdbc.sql("UPDATE test_ci_token SET revoked_at = CASE WHEN created_at > :at THEN created_at ELSE :at END, revoked_by = :by "
                + "WHERE id = :id AND revoked_at IS NULL")
                .param("at", UtcTime.toDb(revokedAt))
                .param("by", revokedBy)
                .param("id", id)
                .update() == 1;
    }

    private static CiToken readRow(ResultSet rs) throws SQLException {
        return new CiToken(
                rs.getString("id"),
                rs.getString("project_id"),
                rs.getString("milestone_id"),
                rs.getString("label"),
                rs.getString("token_prefix"),
                rs.getString("token_hash"),
                rs.getString("allowed_scope"),
                rs.getString("created_by"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "expires_at")),
                UtcTime.read(rs, "last_used_at"),
                UtcTime.read(rs, "revoked_at"),
                rs.getString("revoked_by"));
    }
}
