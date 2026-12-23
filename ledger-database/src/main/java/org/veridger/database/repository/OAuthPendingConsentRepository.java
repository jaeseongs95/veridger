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
import org.veridger.domain.model.OAuthPendingConsent;

/** Plain ANSI SQL persistence for pending OAuth consent bindings ({@code oauth_pending_consent}). */
@Repository
@Validated
public class OAuthPendingConsentRepository {

    private static final String COLUMNS = "consent_id, client_id, owner_identity, redirect_uri, client_state, "
            + "code_challenge, resource_uri, granted_scopes, created_at, expires_at, consumed_at";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public OAuthPendingConsentRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    public void insert(@Valid OAuthPendingConsent consent) {
        jdbc.sql("INSERT INTO oauth_pending_consent (" + COLUMNS + ") VALUES (:consentId, :clientId, :ownerIdentity, "
                + ":redirectUri, :clientState, :codeChallenge, :resourceUri, :grantedScopes, :createdAt, :expiresAt, "
                + ":consumedAt)")
                .param("consentId", consent.consentId())
                .param("clientId", consent.clientId())
                .param("ownerIdentity", consent.ownerIdentity())
                .param("redirectUri", consent.redirectUri())
                .param("clientState", consent.clientState(), Types.VARCHAR)
                .param("codeChallenge", consent.codeChallenge())
                .param("resourceUri", consent.resourceUri())
                .param("grantedScopes", consent.grantedScopes())
                .param("createdAt", UtcTime.toDb(consent.createdAt()))
                .param("expiresAt", UtcTime.toDb(consent.expiresAt()))
                .param("consumedAt", UtcTime.toDb(consent.consumedAt()), Types.TIMESTAMP)
                .update();
    }

    public Optional<OAuthPendingConsent> findByConsentId(String consentId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_pending_consent WHERE consent_id = :id")
                .param("id", consentId)
                .query((rs, _) -> readRow(rs))
                .optional();
    }

    public long countLive(Instant now) {
        return jdbc.sql("SELECT COUNT(*) FROM oauth_pending_consent WHERE consumed_at IS NULL AND expires_at > :now")
                .param("now", UtcTime.toDb(now))
                .query(Long.class)
                .single();
    }

    public long countLiveByClient(String clientId, Instant now) {
        return jdbc.sql("SELECT COUNT(*) FROM oauth_pending_consent "
                + "WHERE client_id = :clientId AND consumed_at IS NULL AND expires_at > :now")
                .param("clientId", clientId)
                .param("now", UtcTime.toDb(now))
                .query(Long.class)
                .single();
    }

    public boolean consume(String consentId, String ownerIdentity, Instant now) {
        return jdbc.sql("UPDATE oauth_pending_consent SET consumed_at = :now "
                + "WHERE consent_id = :id AND owner_identity = :owner AND consumed_at IS NULL AND expires_at > :now")
                .param("now", UtcTime.toDb(now))
                .param("id", consentId)
                .param("owner", ownerIdentity)
                .update() == 1;
    }

    /** Clears all unconsumed pending consent rows (owner action). */
    public int clearUnconsumed() {
        return jdbc.sql("DELETE FROM oauth_pending_consent WHERE consumed_at IS NULL").update();
    }

    /** Deletes expired or consumed rows older than {@code now} in bounded batches. */
    public int pruneExpiredOrConsumed(Instant now, int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        String selectSql = sql.applyLimit("SELECT consent_id FROM oauth_pending_consent "
                + "WHERE consumed_at IS NOT NULL OR expires_at <= :now "
                + "ORDER BY expires_at ASC, consent_id ASC", ":row_count");
        List<String> ids = jdbc.sql(selectSql)
                .param("now", UtcTime.toDb(now))
                .param("row_count", batchSize)
                .query((rs, _) -> rs.getString(1))
                .list();
        int deleted = 0;
        for (List<String> chunk : InLists.chunks(ids)) {
            deleted += jdbc.sql("DELETE FROM oauth_pending_consent WHERE consent_id IN (:ids)")
                    .param("ids", chunk)
                    .update();
        }
        return deleted;
    }

    private static OAuthPendingConsent readRow(ResultSet rs) throws SQLException {
        return new OAuthPendingConsent(
                rs.getString("consent_id"),
                rs.getString("client_id"),
                rs.getString("owner_identity"),
                rs.getString("redirect_uri"),
                rs.getString("client_state"),
                rs.getString("code_challenge"),
                rs.getString("resource_uri"),
                rs.getString("granted_scopes"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "expires_at")),
                UtcTime.read(rs, "consumed_at"));
    }
}
