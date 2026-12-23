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
import org.veridger.domain.model.OAuthKeyRequest;

/** Plain ANSI SQL persistence for OAuth signing key rotation requests ({@code oauth_key_request}). */
@Repository
@Validated
public class OAuthKeyRequestRepository {

    private static final String COLUMNS = "id, requested_by, requested_at, fulfilled_at, new_key_id, note";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public OAuthKeyRequestRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    public void insert(@Valid OAuthKeyRequest request) {
        jdbc.sql("INSERT INTO oauth_key_request (" + COLUMNS + ") VALUES (:id, :requestedBy, :requestedAt, "
                + ":fulfilledAt, :newKeyId, :note)")
                .param("id", request.id())
                .param("requestedBy", request.requestedBy())
                .param("requestedAt", UtcTime.toDb(request.requestedAt()))
                .param("fulfilledAt", UtcTime.toDb(request.fulfilledAt()), Types.TIMESTAMP)
                .param("newKeyId", request.newKeyId(), Types.VARCHAR)
                .param("note", request.note(), Types.VARCHAR)
                .update();
    }

    public List<OAuthKeyRequest> findPending() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_key_request WHERE fulfilled_at IS NULL "
                + "ORDER BY requested_at, id")
                .query((rs, _) -> readRow(rs))
                .list();
    }

    public List<OAuthKeyRequest> findRecent(int limit) {
        return jdbc.sql(sql.applyLimit("SELECT " + COLUMNS + " FROM oauth_key_request "
                + "ORDER BY requested_at DESC, id ASC", ":row_count"))
                .param("row_count", limit)
                .query((rs, _) -> readRow(rs))
                .list();
    }

    public Optional<Instant> latestRequestedAt() {
        return jdbc.sql(sql.applyLimit("SELECT requested_at FROM oauth_key_request "
                + "ORDER BY requested_at DESC, id ASC", ":row_count"))
                .param("row_count", 1)
                .query((rs, _) -> Objects.requireNonNull(UtcTime.read(rs, "requested_at")))
                .optional();
    }

    public int fulfillAllPending(Instant fulfilledAt, String newKeyId) {
        return jdbc.sql("UPDATE oauth_key_request SET fulfilled_at = :at, new_key_id = :keyId "
                + "WHERE fulfilled_at IS NULL")
                .param("at", UtcTime.toDb(fulfilledAt))
                .param("keyId", newKeyId)
                .update();
    }

    private static OAuthKeyRequest readRow(ResultSet rs) throws SQLException {
        return new OAuthKeyRequest(
                rs.getString("id"),
                rs.getString("requested_by"),
                Objects.requireNonNull(UtcTime.read(rs, "requested_at")),
                UtcTime.read(rs, "fulfilled_at"),
                rs.getString("new_key_id"),
                rs.getString("note"));
    }
}
