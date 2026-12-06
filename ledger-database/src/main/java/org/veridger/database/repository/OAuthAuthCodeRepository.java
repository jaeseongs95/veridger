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
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.value.AuthorId;

/**
 * Plain ANSI SQL persistence for single-use OAuth 2.1 authorization handoffs and hashed authorization codes in
 * {@code oauth_auth_code}.
 */
@Repository
public class OAuthAuthCodeRepository {

    private static final String COLUMNS = "id, handoff_hash, code_hash, client_id, author_id, owner_identity, "
            + "redirect_uri, client_state, code_challenge, resource_uri, granted_scopes, issued_at, "
            + "handoff_expires_at, handed_off_at, expires_at, consumed_at, family_id";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public OAuthAuthCodeRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    public void insertHandoff(OAuthAuthCode handoff) {
        jdbc.sql("INSERT INTO oauth_auth_code (" + COLUMNS + ") VALUES (:id, :handoffHash, :codeHash, :clientId, "
                + ":authorId, :ownerIdentity, :redirectUri, :clientState, :codeChallenge, :resourceUri, "
                + ":grantedScopes, :issuedAt, :handoffExpiresAt, :handedOffAt, :expiresAt, :consumedAt, :familyId)")
                .param("id", handoff.id())
                .param("handoffHash", handoff.handoffHash())
                .param("codeHash", handoff.codeHash())
                .param("clientId", handoff.clientId())
                .param("authorId", handoff.authorId().value())
                .param("ownerIdentity", handoff.ownerIdentity())
                .param("redirectUri", handoff.redirectUri())
                .param("clientState", handoff.clientState())
                .param("codeChallenge", handoff.codeChallenge())
                .param("resourceUri", handoff.resourceUri())
                .param("grantedScopes", handoff.grantedScopes())
                .param("issuedAt", UtcTime.toDb(handoff.issuedAt()))
                .param("handoffExpiresAt", UtcTime.toDb(handoff.handoffExpiresAt()))
                .param("handedOffAt", UtcTime.toDb(handoff.handedOffAt()))
                .param("expiresAt", UtcTime.toDb(handoff.expiresAt()))
                .param("consumedAt", UtcTime.toDb(handoff.consumedAt()))
                .param("familyId", handoff.familyId())
                .update();
    }

    public Optional<OAuthAuthCode> findByHandoffHash(String handoffHash) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_auth_code WHERE handoff_hash = :hash")
                .param("hash", handoffHash)
                .query((rs, n) -> readRow(rs))
                .list().stream()
                .filter(found -> Objects.equals(handoffHash, found.handoffHash()))
                .findFirst();
    }

    /**
     * Atomically transitions a live, unused handoff row into an issued authorization code by writing only
     * {@code code_hash} and {@code handed_off_at}. Returns {@code true} only for the single winning request of the
     * matching owner before {@code handoff_expires_at}.
     */
    public boolean issueCodeForHandoff(String handoffHash, String ownerIdentity, String codeHash, Instant now) {
        return jdbc.sql("UPDATE oauth_auth_code SET code_hash = :codeHash, handed_off_at = :now "
                + "WHERE handoff_hash = :handoffHash AND owner_identity = :owner "
                + "AND code_hash IS NULL AND handoff_expires_at > :now")
                .param("codeHash", codeHash)
                .param("now", UtcTime.toDb(now))
                .param("handoffHash", handoffHash)
                .param("owner", ownerIdentity)
                .update() == 1;
    }

    public Optional<OAuthAuthCode> findByCodeHash(String codeHash) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_auth_code WHERE code_hash = :hash")
                .param("hash", codeHash)
                .query((rs, n) -> readRow(rs))
                .list().stream()
                .filter(found -> Objects.equals(codeHash, found.codeHash()))
                .findFirst();
    }

    /**
     * Atomically consumes a live authorization code once and links it to the issued {@code familyId} so any replay
     * attempt can locate and revoke that token family.
     */
    public boolean consumeCode(long id, String codeHash, String familyId, Instant consumedAt) {
        return jdbc.sql("UPDATE oauth_auth_code SET consumed_at = :at, family_id = :familyId "
                + "WHERE id = :id AND code_hash = :codeHash AND consumed_at IS NULL AND expires_at > :at")
                .param("at", UtcTime.toDb(consumedAt))
                .param("familyId", familyId)
                .param("id", id)
                .param("codeHash", codeHash)
                .update() == 1;
    }

    public int pruneExpired(Instant cutoff, int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        String selectSql = sql.applyLimit("SELECT id FROM oauth_auth_code "
                + "WHERE expires_at < :cutoff ORDER BY expires_at ASC, id ASC", ":row_count");
        List<Long> ids = jdbc.sql(selectSql)
                .param("cutoff", UtcTime.toDb(cutoff))
                .param("row_count", batchSize)
                .query(Long.class)
                .list();
        if (ids.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        for (List<Long> chunk : InLists.chunks(ids)) {
            deleted += jdbc.sql("DELETE FROM oauth_auth_code WHERE id IN (:ids)")
                    .param("ids", chunk)
                    .update();
        }
        return deleted;
    }

    private static OAuthAuthCode readRow(ResultSet rs) throws SQLException {
        return new OAuthAuthCode(
                rs.getLong("id"),
                rs.getString("handoff_hash"),
                rs.getString("code_hash"),
                rs.getString("client_id"),
                AuthorId.of(rs.getString("author_id")),
                rs.getString("owner_identity"),
                rs.getString("redirect_uri"),
                rs.getString("client_state"),
                rs.getString("code_challenge"),
                rs.getString("resource_uri"),
                rs.getString("granted_scopes"),
                UtcTime.read(rs, "issued_at"),
                UtcTime.read(rs, "handoff_expires_at"),
                UtcTime.read(rs, "handed_off_at"),
                UtcTime.read(rs, "expires_at"),
                UtcTime.read(rs, "consumed_at"),
                rs.getString("family_id"));
    }
}
