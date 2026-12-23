// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.Types;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.value.OAuthTokenLifetimes;

/**
 * Plain ANSI SQL persistence for the singleton {@code oauth_token_policy} row holding optional owner-configured OAuth
 * access and refresh token lifetimes shared between the admin web console and the MCP server.
 */
@Repository
@Validated
public class OAuthTokenPolicyRepository {

    public record PolicyRow(@Nullable Integer accessTtlSeconds, @Nullable Integer refreshTtlSeconds,
            @Nullable String updatedBy, @Nullable Instant updatedAt) {
    }

    private final JdbcClient jdbc;

    public OAuthTokenPolicyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public PolicyRow readPolicy() {
        return jdbc.sql("SELECT access_ttl_seconds, refresh_ttl_seconds, updated_by, updated_at "
                        + "FROM oauth_token_policy WHERE id = 1")
                .query((rs, _) -> {
                    int rawAccess = rs.getInt("access_ttl_seconds");
                    Integer access = rs.wasNull() ? null : rawAccess;
                    int rawRefresh = rs.getInt("refresh_ttl_seconds");
                    Integer refresh = rs.wasNull() ? null : rawRefresh;
                    return new PolicyRow(access, refresh, rs.getString("updated_by"),
                            UtcTime.read(rs, "updated_at"));
                })
                .single();
    }

    public void updatePolicy(@Valid @Nullable OAuthTokenLifetimes lifetimes, @Nullable String updatedBy, Instant updatedAt) {
        jdbc.sql("UPDATE oauth_token_policy "
                        + "SET access_ttl_seconds = :access, refresh_ttl_seconds = :refresh, "
                        + "updated_by = :by, updated_at = :at WHERE id = 1")
                .param("access", lifetimes == null ? null : lifetimes.access().toSeconds(), Types.INTEGER)
                .param("refresh", lifetimes == null ? null : lifetimes.refresh().toSeconds(), Types.INTEGER)
                .param("by", updatedBy, Types.VARCHAR)
                .param("at", UtcTime.toDb(updatedAt))
                .update();
    }
}
