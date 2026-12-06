// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.OAuthRefreshToken;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;

/**
 * Plain ANSI SQL persistence for {@code oauth_token_family} and single-use rotating {@code oauth_refresh_token} rows.
 */
@Repository
public class OAuthTokenRepository {

    public record PruneResult(int deletedFamilies, int deletedTokens) {
    }

    private static final String FAMILY_COLUMNS = "family_id, client_id, author_id, resource_uri, granted_scopes, "
            + "approved_by, created_at, refreshed_at, expires_at, revoked_at, revoked_by, revocation_reason";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public OAuthTokenRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    public void insertFamily(OAuthTokenFamily family) {
        String reason = family.revocationReason() == null ? null : family.revocationReason().name();
        jdbc.sql("INSERT INTO oauth_token_family (" + FAMILY_COLUMNS + ") VALUES (:familyId, :clientId, :authorId, "
                + ":resourceUri, :grantedScopes, :approvedBy, :createdAt, :refreshedAt, :expiresAt, :revokedAt, "
                + ":revokedBy, :reason)")
                .param("familyId", family.familyId())
                .param("clientId", family.clientId())
                .param("authorId", family.authorId().value())
                .param("resourceUri", family.resourceUri())
                .param("grantedScopes", family.grantedScopes())
                .param("approvedBy", family.approvedBy())
                .param("createdAt", UtcTime.toDb(family.createdAt()))
                .param("refreshedAt", UtcTime.toDb(family.refreshedAt()))
                .param("expiresAt", UtcTime.toDb(family.expiresAt()))
                .param("revokedAt", UtcTime.toDb(family.revokedAt()))
                .param("revokedBy", family.revokedBy())
                .param("reason", reason)
                .update();
    }

    public void insertRefreshToken(OAuthRefreshToken token) {
        jdbc.sql("INSERT INTO oauth_refresh_token (token_hash, family_id, issued_at, rotated_at) "
                + "VALUES (:tokenHash, :familyId, :issuedAt, :rotatedAt)")
                .param("tokenHash", token.tokenHash())
                .param("familyId", token.familyId())
                .param("issuedAt", UtcTime.toDb(token.issuedAt()))
                .param("rotatedAt", UtcTime.toDb(token.rotatedAt()))
                .update();
    }

    public Optional<OAuthTokenFamily> findFamily(String familyId) {
        return jdbc.sql("SELECT " + FAMILY_COLUMNS + " FROM oauth_token_family WHERE family_id = :id")
                .param("id", familyId)
                .query((rs, n) -> readFamily(rs))
                .list().stream()
                .filter(found -> Objects.equals(familyId, found.familyId()))
                .findFirst();
    }

    public Optional<OAuthRefreshToken> findRefreshToken(String tokenHash) {
        return jdbc.sql("SELECT token_hash, family_id, issued_at, rotated_at FROM oauth_refresh_token "
                + "WHERE token_hash = :hash")
                .param("hash", tokenHash)
                .query((rs, n) -> readToken(rs))
                .list().stream()
                .filter(found -> Objects.equals(tokenHash, found.tokenHash()))
                .findFirst();
    }

    public List<OAuthTokenFamily> findAllFamiliesOrdered() {
        return jdbc.sql("SELECT " + FAMILY_COLUMNS + " FROM oauth_token_family "
                + "ORDER BY created_at DESC, family_id ASC")
                .query((rs, n) -> readFamily(rs))
                .list();
    }

    public List<OAuthTokenFamily> findLiveFamilies(Instant now) {
        return jdbc.sql("SELECT " + FAMILY_COLUMNS + " FROM oauth_token_family "
                + "WHERE revoked_at IS NULL AND expires_at > :now ORDER BY refreshed_at DESC, family_id ASC")
                .param("now", UtcTime.toDb(now))
                .query((rs, n) -> readFamily(rs))
                .list();
    }

    /** Atomically marks an unrotated refresh token as rotated; returns true only for the single winning caller. */
    public boolean markRefreshTokenRotated(String tokenHash, Instant rotatedAt) {
        return jdbc.sql("UPDATE oauth_refresh_token SET rotated_at = :at "
                + "WHERE token_hash = :hash AND rotated_at IS NULL")
                .param("at", UtcTime.toDb(rotatedAt))
                .param("hash", tokenHash)
                .update() == 1;
    }

    /** Updates {@code refreshed_at} only while the family remains unrevoked and unexpired. */
    public boolean touchRefreshedFamily(String familyId, Instant refreshedAt) {
        return jdbc.sql("UPDATE oauth_token_family SET refreshed_at = :at "
                + "WHERE family_id = :id AND revoked_at IS NULL AND expires_at > :at")
                .param("at", UtcTime.toDb(refreshedAt))
                .param("id", familyId)
                .update() == 1;
    }

    public boolean revokeFamily(String familyId, Instant revokedAt, String revokedBy, OAuthRevocationReason reason) {
        return jdbc.sql("UPDATE oauth_token_family SET revoked_at = :at, revoked_by = :by, "
                + "revocation_reason = :reason WHERE family_id = :id AND revoked_at IS NULL")
                .param("at", UtcTime.toDb(revokedAt))
                .param("by", revokedBy)
                .param("reason", reason.name())
                .param("id", familyId)
                .update() == 1;
    }

    public int revokeLiveFamiliesForClient(String clientId, Instant revokedAt, String revokedBy,
            OAuthRevocationReason reason) {
        return jdbc.sql("UPDATE oauth_token_family SET revoked_at = :at, revoked_by = :by, "
                + "revocation_reason = :reason WHERE client_id = :clientId AND revoked_at IS NULL")
                .param("at", UtcTime.toDb(revokedAt))
                .param("by", revokedBy)
                .param("reason", reason.name())
                .param("clientId", clientId)
                .update();
    }

    public PruneResult pruneExpiredAndRevoked(Instant cutoff, int batchSize) {
        if (batchSize <= 0) {
            return new PruneResult(0, 0);
        }
        String selectSql = sql.applyLimit("SELECT family_id FROM oauth_token_family "
                + "WHERE (revoked_at IS NOT NULL AND revoked_at < :cutoff) "
                + "OR (revoked_at IS NULL AND expires_at < :cutoff) "
                + "ORDER BY expires_at ASC, family_id ASC", ":row_count");
        List<String> familyIds = jdbc.sql(selectSql)
                .param("cutoff", UtcTime.toDb(cutoff))
                .param("row_count", batchSize)
                .query(String.class)
                .list();
        if (familyIds.isEmpty()) {
            return new PruneResult(0, 0);
        }
        int deletedTokens = 0;
        int deletedFamilies = 0;
        for (List<String> chunk : InLists.chunks(familyIds)) {
            deletedTokens += jdbc.sql("DELETE FROM oauth_refresh_token WHERE family_id IN (:ids)")
                    .param("ids", chunk)
                    .update();
            deletedFamilies += jdbc.sql("DELETE FROM oauth_token_family WHERE family_id IN (:ids)")
                    .param("ids", chunk)
                    .update();
        }
        return new PruneResult(deletedFamilies, deletedTokens);
    }

    private static OAuthTokenFamily readFamily(ResultSet rs) throws SQLException {
        String reason = rs.getString("revocation_reason");
        return new OAuthTokenFamily(
                rs.getString("family_id"),
                rs.getString("client_id"),
                AuthorId.of(rs.getString("author_id")),
                rs.getString("resource_uri"),
                rs.getString("granted_scopes"),
                rs.getString("approved_by"),
                UtcTime.read(rs, "created_at"),
                UtcTime.read(rs, "refreshed_at"),
                UtcTime.read(rs, "expires_at"),
                UtcTime.read(rs, "revoked_at"),
                rs.getString("revoked_by"),
                reason == null ? null : OAuthRevocationReason.valueOf(reason));
    }

    private static OAuthRefreshToken readToken(ResultSet rs) throws SQLException {
        return new OAuthRefreshToken(
                rs.getString("token_hash"),
                rs.getString("family_id"),
                UtcTime.read(rs, "issued_at"),
                UtcTime.read(rs, "rotated_at"));
    }
}
