// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.GrantPreset;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.validation.Between;

/**
 * Plain ANSI SQL persistence for owner-defined session permission presets ({@code grant_preset} and
 * {@code grant_preset_scope}).
 */
@Repository
@Validated
public class GrantPresetRepository {

    private static final String SELECT_JOIN_PREFIX =
            "SELECT p.preset_id, p.name, p.description, p.default_expiry_days, p.version, p.created_at, p.updated_at, "
                    + "s.grant_scope "
                    + "FROM grant_preset p LEFT JOIN grant_preset_scope s ON s.preset_id = p.preset_id ";

    private record JoinedRow(String id, String name, @Nullable String description, @Nullable Integer defaultExpiryDays,
            long version, Instant createdAt, Instant updatedAt, @Nullable Scope scope) {
    }

    private final JdbcClient jdbc;

    public GrantPresetRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Lists all presets ordered case-insensitively by {@code name_key}, then {@code preset_id} in a single snapshot. */
    public List<GrantPreset> findAll() {
        List<JoinedRow> rows = jdbc.sql(SELECT_JOIN_PREFIX + "ORDER BY p.name_key, p.preset_id, s.grant_scope")
                .query((rs, _) -> mapJoinedRow(rs))
                .list();
        return aggregate(rows);
    }

    /** Loads a single preset and its scopes atomically in one query, or empty if it does not exist. */
    public Optional<GrantPreset> findById(String presetId) {
        List<GrantPreset> found = aggregate(jdbc.sql(
                        SELECT_JOIN_PREFIX + "WHERE p.preset_id = :id ORDER BY s.grant_scope")
                .param("id", presetId)
                .query((rs, _) -> mapJoinedRow(rs))
                .list());
        return found.isEmpty() ? Optional.empty() : Optional.of(found.getFirst());
    }

    public int count() {
        return jdbc.sql("SELECT COUNT(*) FROM grant_preset").query(Integer.class).single();
    }

    public boolean existsByNameKey(String nameKey, @Nullable String excludePresetId) {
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

    public void insert(@Valid GrantPreset preset, String nameKey) {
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
    public boolean update(String presetId, String name, String nameKey, @Nullable String description,
            @Between(min = GrantPreset.EXPIRY_DAYS_MIN, max = GrantPreset.EXPIRY_DAYS_MAX, path = "defaultExpiryDays")
            @Nullable Integer defaultExpiryDays, List<Scope> scopes, long expectedVersion, Instant updatedAt) {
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

    private static JoinedRow mapJoinedRow(ResultSet rs) throws SQLException {
        Integer expiryDays = rs.getObject("default_expiry_days") == null ? null : rs.getInt("default_expiry_days");
        String rawScope = rs.getString("grant_scope");
        return new JoinedRow(
                rs.getString("preset_id"),
                rs.getString("name"),
                rs.getString("description"),
                expiryDays,
                rs.getLong("version"),
                Objects.requireNonNull(UtcTime.fromDb(rs.getObject("created_at", LocalDateTime.class))),
                Objects.requireNonNull(UtcTime.fromDb(rs.getObject("updated_at", LocalDateTime.class))),
                rawScope == null ? null : Scope.valueOf(rawScope));
    }

    private static List<GrantPreset> aggregate(List<JoinedRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<String, JoinedRow> headers = new LinkedHashMap<>();
        Map<String, List<Scope>> scopesByPreset = new LinkedHashMap<>();
        for (JoinedRow row : rows) {
            headers.putIfAbsent(row.id(), row);
            List<Scope> scopes = scopesByPreset.computeIfAbsent(row.id(), ignored -> new ArrayList<>());
            Scope scope = row.scope();
            if (scope != null) {
                scopes.add(scope);
            }
        }
        return headers.values().stream()
                .map(h -> new GrantPreset(h.id(), h.name(), h.description(),
                        Objects.requireNonNull(scopesByPreset.get(h.id())),
                        h.defaultExpiryDays(), h.version(), h.createdAt(), h.updatedAt()))
                .toList();
    }
}
