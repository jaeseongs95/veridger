// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.Types;
import java.time.Instant;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;

/**
 * Plain ANSI SQL persistence for the singleton {@code oauth_token_policy} row holding optional owner-configured OAuth
 * access and refresh token lifetimes shared between the admin web console and the MCP server.
 */
@Repository
public class OAuthTokenPolicyRepository {

    public record PolicyRow(@Nullable Integer accessTtlSeconds, @Nullable Integer refreshTtlSeconds,
            @Nullable String updatedBy, Instant updatedAt) {
    }

    private final JdbcClient jdbc;

    public OAuthTokenPolicyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PolicyRow readPolicy() {
        return jdbc.sql("SELECT access_ttl_seconds, refresh_ttl_seconds, updated_by, updated_at "
                        + "FROM oauth_token_policy WHERE id = 1")
                .query((rs, n) -> {
                    int rawAccess = rs.getInt("access_ttl_seconds");
                    Integer access = rs.wasNull() ? null : rawAccess;
                    int rawRefresh = rs.getInt("refresh_ttl_seconds");
                    Integer refresh = rs.wasNull() ? null : rawRefresh;
                    return new PolicyRow(access, refresh, rs.getString("updated_by"),
                            Objects.requireNonNull(UtcTime.read(rs, "updated_at")));
                })
                .single();
    }

    public void updatePolicy(@Nullable Integer accessTtlSeconds, @Nullable Integer refreshTtlSeconds,
            @Nullable String updatedBy, Instant updatedAt) {
        jdbc.sql("UPDATE oauth_token_policy "
                        + "SET access_ttl_seconds = :access, refresh_ttl_seconds = :refresh, "
                        + "updated_by = :by, updated_at = :at WHERE id = 1")
                .param("access", accessTtlSeconds, Types.INTEGER)
                .param("refresh", refreshTtlSeconds, Types.INTEGER)
                .param("by", updatedBy, Types.VARCHAR)
                .param("at", UtcTime.toDb(updatedAt))
                .update();
    }
}
