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
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.value.JsonDocument;

/** Plain ANSI SQL persistence for {@code oauth_client}. */
@Repository
public class OAuthClientRepository {

    /** Database row of {@code oauth_client}; {@code redirectUrisJson} is parsed/written by the application's JSON mapper. */
    public record ClientRow(String clientId, String secretHash, String clientName, JsonDocument redirectUrisJson,
            OAuthRegistrationKind registrationKind, OAuthClientAuthMethod authMethod, Instant createdAt,
            String createdBy, Instant revokedAt, String revokedBy) {
    }

    private static final String COLUMNS = "client_id, secret_hash, client_name, redirect_uris_json, reg_kind, "
            + "auth_method, created_at, created_by, revoked_at, revoked_by";

    private final JdbcClient jdbc;

    public OAuthClientRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(ClientRow client) {
        jdbc.sql("INSERT INTO oauth_client (" + COLUMNS + ") VALUES (:clientId, :secretHash, :clientName, "
                + ":redirectUrisJson, :regKind, :authMethod, :createdAt, :createdBy, :revokedAt, :revokedBy)")
                .param("clientId", client.clientId())
                .param("secretHash", client.secretHash())
                .param("clientName", client.clientName())
                .param("redirectUrisJson", client.redirectUrisJson().text())
                .param("regKind", client.registrationKind().name())
                .param("authMethod", client.authMethod().name())
                .param("createdAt", UtcTime.toDb(client.createdAt()))
                .param("createdBy", client.createdBy())
                .param("revokedAt", UtcTime.toDb(client.revokedAt()))
                .param("revokedBy", client.revokedBy())
                .update();
    }

    public Optional<ClientRow> findByClientId(String clientId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_client WHERE client_id = :clientId")
                .param("clientId", clientId)
                .query((rs, n) -> readRow(rs))
                .list().stream()
                .filter(found -> Objects.equals(clientId, found.clientId()))
                .findFirst();
    }

    public List<ClientRow> findAllOrdered() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_client ORDER BY created_at DESC, client_id ASC")
                .query((rs, n) -> readRow(rs))
                .list();
    }

    public boolean revoke(String clientId, Instant revokedAt, String revokedBy) {
        return jdbc.sql("UPDATE oauth_client SET revoked_at = :at, revoked_by = :by "
                + "WHERE client_id = :id AND revoked_at IS NULL")
                .param("at", UtcTime.toDb(revokedAt))
                .param("by", revokedBy)
                .param("id", clientId)
                .update() == 1;
    }

    /**
     * Locks the row of a live client until the transaction ends and answers whether the client is live (a write of
     * nothing, as the counters are locked). A revocation of the client waits for the lock, and a lock taken after a
     * revocation committed finds the client revoked.
     */
    public boolean lockLive(String clientId) {
        return jdbc.sql("UPDATE oauth_client SET revoked_at = NULL WHERE client_id = :id AND revoked_at IS NULL")
                .param("id", clientId)
                .update() == 1;
    }

    private static ClientRow readRow(ResultSet rs) throws SQLException {
        return new ClientRow(
                rs.getString("client_id"),
                rs.getString("secret_hash"),
                rs.getString("client_name"),
                JsonDocument.of(rs.getString("redirect_uris_json")),
                OAuthRegistrationKind.valueOf(rs.getString("reg_kind")),
                OAuthClientAuthMethod.valueOf(rs.getString("auth_method")),
                UtcTime.read(rs, "created_at"),
                rs.getString("created_by"),
                UtcTime.read(rs, "revoked_at"),
                rs.getString("revoked_by"));
    }
}
