// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.validation.Between;
import org.veridger.domain.value.JsonDocument;

/** Plain ANSI SQL persistence for vendor-neutral project CI OIDC trust policies ({@code test_oidc_trust}). */
@Repository
@Validated
@RequiredArgsConstructor
public class OidcTrustRepository {

    /** Raw database row of {@code test_oidc_trust}; claim rules JSON is parsed by the application layer. */
    public record PolicyRow(String id, String projectId, String label, String issuer, String audience,
            String subjectPattern, JsonDocument claimRulesJson, @Between(min = 0, max = 1) int allowSyncFlag,
            @Between(min = 0, max = 1) int allowPrivateJwksFlag,
            @Nullable String refClaim, @Nullable String commitClaim, OidcTrustState state,
            @PositiveOrZero long version, String createdBy, Instant createdAt, String updatedBy, Instant updatedAt) {
    }

    private static final String COLUMNS = "id, project_id, label, issuer, audience, subject_pattern, "
            + "claim_rules_json, allow_sync, allow_private_jwks, ref_claim, commit_claim, state, version, "
            + "created_by, created_at, updated_by, updated_at";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public void insert(@Valid PolicyRow row) {
        jdbc.sql("INSERT INTO test_oidc_trust (" + COLUMNS + ") VALUES (:id, :projectId, :label, :issuer, :audience, "
                + ":subjectPattern, :claimRulesJson, :allowSync, :allowPrivateJwks, :refClaim, :commitClaim, :state, "
                + ":version, :createdBy, :createdAt, :updatedBy, :updatedAt)")
                .param("id", row.id())
                .param("projectId", row.projectId())
                .param("label", row.label())
                .param("issuer", row.issuer())
                .param("audience", row.audience())
                .param("subjectPattern", row.subjectPattern())
                .param("claimRulesJson", row.claimRulesJson().text())
                .param("allowSync", row.allowSyncFlag())
                .param("allowPrivateJwks", row.allowPrivateJwksFlag())
                .param("refClaim", row.refClaim(), Types.VARCHAR)
                .param("commitClaim", row.commitClaim(), Types.VARCHAR)
                .param("state", row.state().name())
                .param("version", row.version())
                .param("createdBy", row.createdBy())
                .param("createdAt", UtcTime.toDb(row.createdAt()))
                .param("updatedBy", row.updatedBy())
                .param("updatedAt", UtcTime.toDb(row.updatedAt()))
                .update();
    }

    public boolean update(@Valid PolicyRow row, long expectedVersion) {
        return jdbc.sql("UPDATE test_oidc_trust SET label = :label, issuer = :issuer, audience = :audience, "
                + "subject_pattern = :subjectPattern, claim_rules_json = :claimRulesJson, allow_sync = :allowSync, "
                + "allow_private_jwks = :allowPrivateJwks, ref_claim = :refClaim, commit_claim = :commitClaim, "
                + "state = :state, version = version + 1, updated_by = :updatedBy, updated_at = :updatedAt "
                + "WHERE id = :id AND version = :expectedVersion")
                .param("label", row.label())
                .param("issuer", row.issuer())
                .param("audience", row.audience())
                .param("subjectPattern", row.subjectPattern())
                .param("claimRulesJson", row.claimRulesJson().text())
                .param("allowSync", row.allowSyncFlag())
                .param("allowPrivateJwks", row.allowPrivateJwksFlag())
                .param("refClaim", row.refClaim(), Types.VARCHAR)
                .param("commitClaim", row.commitClaim(), Types.VARCHAR)
                .param("state", row.state().name())
                .param("updatedBy", row.updatedBy())
                .param("updatedAt", UtcTime.toDb(row.updatedAt()))
                .param("id", row.id())
                .param("expectedVersion", expectedVersion)
                .update() == 1;
    }

    public boolean updateState(String id, OidcTrustState nextState, long expectedVersion, String updatedBy,
            Instant updatedAt) {
        return jdbc.sql("UPDATE test_oidc_trust SET state = :state, version = version + 1, "
                + "updated_by = :updatedBy, updated_at = :updatedAt "
                + "WHERE id = :id AND version = :expectedVersion")
                .param("state", nextState.name())
                .param("updatedBy", updatedBy)
                .param("updatedAt", UtcTime.toDb(updatedAt))
                .param("id", id)
                .param("expectedVersion", expectedVersion)
                .update() == 1;
    }

    /**
     * True when the policy is active; it then stays so until the transaction ends, as a change of the policy waits for the row that
     * this conditional UPDATE writes. False when the policy is not active, also when a change that it waited for ended it.
     */
    public boolean holdActive(String id) {
        return jdbc.sql("UPDATE test_oidc_trust SET state = :active WHERE id = :id AND state = :active")
                .param("active", OidcTrustState.ACTIVE.name())
                .param("id", id)
                .update() == 1;
    }

    public Optional<PolicyRow> findById(String id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_oidc_trust WHERE id = :id")
                .param("id", id)
                .query((rs, _) -> readRow(rs))
                .optional();
    }

    public List<PolicyRow> listByProject(String projectId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_oidc_trust WHERE project_id = :projectId "
                + "ORDER BY created_at DESC, id")
                .param("projectId", projectId)
                .query((rs, _) -> readRow(rs))
                .list();
    }

    public List<PolicyRow> listActiveByProjectAndIssuer(String projectId, String issuer) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM test_oidc_trust WHERE project_id = :projectId "
                + "AND issuer = :issuer AND state = :active ORDER BY id")
                .param("projectId", projectId)
                .param("issuer", issuer)
                .param("active", OidcTrustState.ACTIVE.name())
                .query((rs, _) -> readRow(rs))
                .list();
    }

    public List<PolicyRow> listAll(int limit) {
        return jdbc.sql(sql.applyLimit("SELECT " + COLUMNS + " FROM test_oidc_trust ORDER BY created_at DESC, id ASC",
                ":row_count"))
                .param("row_count", limit)
                .query((rs, _) -> readRow(rs))
                .list();
    }

    public boolean hasActivePolicyForIssuer(String issuer) {
        return jdbc.sql("SELECT COUNT(*) FROM test_oidc_trust WHERE issuer = :issuer AND state = :active")
                .param("issuer", issuer)
                .param("active", OidcTrustState.ACTIVE.name())
                .query(Long.class)
                .single() > 0;
    }

    public boolean hasActivePrivateJwksPolicyForIssuer(String issuer) {
        return jdbc.sql("SELECT COUNT(*) FROM test_oidc_trust WHERE issuer = :issuer AND state = :active "
                + "AND allow_private_jwks = 1")
                .param("issuer", issuer)
                .param("active", OidcTrustState.ACTIVE.name())
                .query(Long.class)
                .single() > 0;
    }

    private static PolicyRow readRow(ResultSet rs) throws SQLException {
        return new PolicyRow(
                rs.getString("id"),
                rs.getString("project_id"),
                rs.getString("label"),
                rs.getString("issuer"),
                rs.getString("audience"),
                rs.getString("subject_pattern"),
                JsonDocument.of(rs.getString("claim_rules_json")),
                rs.getInt("allow_sync"),
                rs.getInt("allow_private_jwks"),
                rs.getString("ref_claim"),
                rs.getString("commit_claim"),
                OidcTrustState.valueOf(rs.getString("state")),
                rs.getLong("version"),
                rs.getString("created_by"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                rs.getString("updated_by"),
                Objects.requireNonNull(UtcTime.read(rs, "updated_at")));
    }
}
