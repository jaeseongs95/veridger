// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.Scope;

/**
 * Plain ANSI SQL persistence for owner-defined session permission presets ({@code grant_preset} and
 * {@code grant_preset_scope}).
 */
@Repository
public class GrantPresetRepository {

    private record HeaderRow(String id, String name, String description, Integer defaultExpiryDays, long version,
            Instant createdAt, Instant updatedAt) {
    }

    private record ScopeRow(String presetId, Scope scope) {
    }

    private final JdbcClient jdbc;

    public GrantPresetRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Lists all presets ordered case-insensitively by {@code name_key}, then {@code preset_id}. */
    public List<GrantPreset> findAll() {
        List<HeaderRow> headers = jdbc.sql(
                "SELECT preset_id, name, description, default_expiry_days, version, created_at, updated_at "
                        + "FROM grant_preset ORDER BY name_key, preset_id")
                .query(GrantPresetRepository::mapHeader)
                .list();
        if (headers.isEmpty()) {
            return List.of();
        }
        Map<String, List<Scope>> scopesByPreset = new LinkedHashMap<>();
        headers.forEach(h -> scopesByPreset.put(h.id(), new ArrayList<>()));
        jdbc.sql("SELECT preset_id, grant_scope FROM grant_preset_scope ORDER BY preset_id, grant_scope")
                .query((rs, rowNum) -> new ScopeRow(rs.getString("preset_id"), Scope.valueOf(rs.getString("grant_scope"))))
                .list()
                .forEach(s -> {
                    List<Scope> list = scopesByPreset.get(s.presetId());
                    if (list != null) {
                        list.add(s.scope());
                    }
                });
        return headers.stream()
                .map(h -> new GrantPreset(h.id(), h.name(), h.description(), scopesByPreset.get(h.id()),
                        h.defaultExpiryDays(), h.version(), h.createdAt(), h.updatedAt()))
                .toList();
    }

    /** Loads a single preset by id, or empty if it does not exist. */
    public Optional<GrantPreset> findById(String presetId) {
        return jdbc.sql(
                "SELECT preset_id, name, description, default_expiry_days, version, created_at, updated_at "
                        + "FROM grant_preset WHERE preset_id = :id")
                .param("id", presetId)
                .query(GrantPresetRepository::mapHeader)
                .optional()
                .map(h -> {
                    List<Scope> scopes = jdbc.sql(
                            "SELECT grant_scope FROM grant_preset_scope WHERE preset_id = :id ORDER BY grant_scope")
                            .param("id", presetId)
                            .query((rs, rowNum) -> Scope.valueOf(rs.getString("grant_scope")))
                            .list();
                    return new GrantPreset(h.id(), h.name(), h.description(), scopes, h.defaultExpiryDays(),
                            h.version(), h.createdAt(), h.updatedAt());
                });
    }

    public int count() {
        return jdbc.sql("SELECT COUNT(*) FROM grant_preset").query(Integer.class).single();
    }

    public boolean existsByNameKey(String nameKey, String excludePresetId) {
        if (excludePresetId == null) {
            return jdbc.sql("SELECT COUNT(*) FROM grant_preset WHERE name_key = :key")
                    .param("key", nameKey)
                    .query(Integer.class).single() > 0;
        }
        return jdbc.sql("SELECT COUNT(*) FROM grant_preset WHERE name_key = :key AND preset_id <> :excludeId")
                .param("key", nameKey)
                .param("excludeId", excludePresetId)
                .query(Integer.class).single() > 0;
    }

    public void insert(GrantPreset preset, String nameKey) {
        jdbc.sql("INSERT INTO grant_preset (preset_id, name, name_key, description, default_expiry_days, version, "
                + "created_at, updated_at) VALUES (:id, :name, :nameKey, :description, :expiryDays, :version, "
                + ":createdAt, :updatedAt)")
                .param("id", preset.id())
                .param("name", preset.name())
                .param("nameKey", nameKey)
                .param("description", preset.description(), Types.VARCHAR)
                .param("expiryDays", preset.defaultExpiryDays(), Types.INTEGER)
                .param("version", preset.version())
                .param("createdAt", UtcTime.toDb(preset.createdAt()))
                .param("updatedAt", UtcTime.toDb(preset.updatedAt()))
                .update();
        insertScopes(preset.id(), preset.scopes());
    }

    /**
     * Updates the preset header with optimistic locking on {@code expectedVersion} and replaces its scope set in the
     * same transaction when the version matches.
     */
    public boolean update(String presetId, String name, String nameKey, String description, Integer defaultExpiryDays,
            List<Scope> scopes, long expectedVersion, Instant updatedAt) {
        int updated = jdbc.sql("UPDATE grant_preset SET name = :name, name_key = :nameKey, description = :description, "
                + "default_expiry_days = :expiryDays, version = version + 1, updated_at = :updatedAt "
                + "WHERE preset_id = :id AND version = :expectedVersion")
                .param("name", name)
                .param("nameKey", nameKey)
                .param("description", description, Types.VARCHAR)
                .param("expiryDays", defaultExpiryDays, Types.INTEGER)
                .param("updatedAt", UtcTime.toDb(updatedAt))
                .param("id", presetId)
                .param("expectedVersion", expectedVersion)
                .update();
        if (updated != 1) {
            return false;
        }
        jdbc.sql("DELETE FROM grant_preset_scope WHERE preset_id = :id")
                .param("id", presetId)
                .update();
        insertScopes(presetId, scopes);
        return true;
    }

    /** Deletes a preset when {@code expectedVersion} matches (cascade removes child {@code grant_preset_scope} rows). */
    public boolean delete(String presetId, long expectedVersion) {
        return jdbc.sql("DELETE FROM grant_preset WHERE preset_id = :id AND version = :expectedVersion")
                .param("id", presetId)
                .param("expectedVersion", expectedVersion)
                .update() == 1;
    }

    private void insertScopes(String presetId, List<Scope> scopes) {
        for (Scope scope : scopes) {
            jdbc.sql("INSERT INTO grant_preset_scope (preset_id, grant_scope) VALUES (:id, :scope)")
                    .param("id", presetId)
                    .param("scope", scope.name())
                    .update();
        }
    }

    private static HeaderRow mapHeader(ResultSet rs, int rowNum) throws SQLException {
        Integer expiryDays = rs.getObject("default_expiry_days") == null ? null : rs.getInt("default_expiry_days");
        return new HeaderRow(
                rs.getString("preset_id"),
                rs.getString("name"),
                rs.getString("description"),
                expiryDays,
                rs.getLong("version"),
                UtcTime.fromDb(rs.getObject("created_at", LocalDateTime.class)),
                UtcTime.fromDb(rs.getObject("updated_at", LocalDateTime.class)));
    }
}
