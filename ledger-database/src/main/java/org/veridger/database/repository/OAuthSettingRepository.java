// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.OAuthOperationalState;
import org.veridger.domain.validation.Between;
import org.veridger.domain.value.JsonDocument;

/** Plain ANSI SQL persistence for the singleton {@code oauth_setting} table. */
@Repository
@Validated
@RequiredArgsConstructor
public class OAuthSettingRepository {

    public record SettingRow(OAuthOperationalState opState, @Nullable Integer dcrEnabledFlag,
            @Nullable Integer dcrMaxClients, @Nullable Integer pruneRetentionSec,
            @Nullable JsonDocument dcrRedirectHostsJson, @Nullable String updatedBy, @Nullable Instant updatedAt) {
    }

    private final JdbcClient jdbc;

    public SettingRow read() {
        return jdbc.sql("SELECT op_state, dcr_enabled, dcr_max_clients, prune_retention_sec, dcr_redirect_hosts, "
                + "updated_by, updated_at FROM oauth_setting WHERE id = 1")
                .query((rs, _) -> readRow(rs))
                .single();
    }

    public void update(OAuthOperationalState opState, @Between(min = 0, max = 1) @Nullable Integer dcrEnabledFlag,
            @Between(min = 1, max = 10_000) @Nullable Integer dcrMaxClients,
            @Between(min = 900, max = Integer.MAX_VALUE) @Nullable Integer pruneRetentionSec,
            @Nullable JsonDocument dcrRedirectHostsJson, @Nullable String updatedBy, @Nullable Instant updatedAt) {
        String hostsText = dcrRedirectHostsJson == null ? null : dcrRedirectHostsJson.text();
        jdbc.sql("UPDATE oauth_setting SET op_state = :opState, dcr_enabled = :dcrEnabled, "
                + "dcr_max_clients = :dcrMaxClients, prune_retention_sec = :pruneRetentionSec, "
                + "dcr_redirect_hosts = :dcrRedirectHosts, updated_by = :updatedBy, updated_at = :updatedAt "
                + "WHERE id = 1")
                .param("opState", opState.name())
                .param("dcrEnabled", dcrEnabledFlag, Types.INTEGER)
                .param("dcrMaxClients", dcrMaxClients, Types.INTEGER)
                .param("pruneRetentionSec", pruneRetentionSec, Types.INTEGER)
                .param("dcrRedirectHosts", hostsText, Types.VARCHAR)
                .param("updatedBy", updatedBy, Types.VARCHAR)
                .param("updatedAt", UtcTime.toDb(updatedAt), Types.TIMESTAMP)
                .update();
    }

    static SettingRow readRow(ResultSet rs) throws SQLException {
        String hostsRaw = rs.getString("dcr_redirect_hosts");
        return new SettingRow(
                OAuthOperationalState.valueOf(rs.getString("op_state")),
                rs.getObject("dcr_enabled", Integer.class),
                rs.getObject("dcr_max_clients", Integer.class),
                rs.getObject("prune_retention_sec", Integer.class),
                hostsRaw == null ? null : JsonDocument.of(hostsRaw),
                rs.getString("updated_by"),
                UtcTime.read(rs, "updated_at"));
    }
}
