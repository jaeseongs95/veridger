// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import jakarta.validation.Valid;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRegistrationKind;
import org.veridger.domain.validation.Inconsistencies;
import org.veridger.domain.validation.SelfConsistent;
import org.veridger.domain.value.JsonDocument;

/**
 * Plain ANSI SQL persistence for {@code oauth_client}. Rows are deleted only by the retention cleanup, and only rows of
 * dynamically registered clients that no authorization code and no token family refers to.
 */
@Repository
@Validated
public class OAuthClientRepository {

    /** Database row of {@code oauth_client}; {@code redirectUrisJson} is parsed/written by the application's JSON mapper. */
    public record ClientRow(String clientId, @Nullable String secretHash, @Nullable String clientName,
            JsonDocument redirectUrisJson, OAuthRegistrationKind registrationKind, OAuthClientAuthMethod authMethod,
            Instant createdAt, String createdBy, @Nullable Instant revokedAt, @Nullable String revokedBy)
            implements SelfConsistent {

        @Override
        public List<ValidationIssue> inconsistencies() {
            return new Inconsistencies()
                    .when((authMethod == OAuthClientAuthMethod.NONE) == (secretHash != null), "secret_hash",
                            ValidationReason.SET_EXACTLY_FOR, "an authentication method with a secret")
                    .when(revokedAt != null && revokedAt.isBefore(createdAt), "revoked_at",
                            ValidationReason.MUST_NOT_BE_BEFORE, "created_at")
                    .list();
        }
    }

    private static final String COLUMNS = "client_id, secret_hash, client_name, redirect_uris_json, reg_kind, "
            + "auth_method, created_at, created_by, revoked_at, revoked_by";

    /** No authorization code, no token family, and no pending consent refers to the client (plain ANSI DELETE). */
    private static final String UNREFERENCED = "NOT EXISTS (SELECT 1 FROM oauth_auth_code "
            + "WHERE oauth_auth_code.client_id = oauth_client.client_id) AND NOT EXISTS (SELECT 1 FROM oauth_token_family "
            + "WHERE oauth_token_family.client_id = oauth_client.client_id) AND NOT EXISTS (SELECT 1 FROM oauth_pending_consent "
            + "WHERE oauth_pending_consent.client_id = oauth_client.client_id)";

    /** No authorization code and no token family refers to the client (used for immediate owner prune after clearing pending consents). */
    private static final String UNUSED_FOR_IMMEDIATE_PRUNE = "NOT EXISTS (SELECT 1 FROM oauth_auth_code "
            + "WHERE oauth_auth_code.client_id = oauth_client.client_id) AND NOT EXISTS (SELECT 1 FROM oauth_token_family "
            + "WHERE oauth_token_family.client_id = oauth_client.client_id)";

    /** Deletes a dynamically registered client that nothing refers to (used once its live row is locked). */
    private static final String DELETE_UNREFERENCED = "DELETE FROM oauth_client WHERE client_id = :id "
            + "AND reg_kind = :regKind AND " + UNREFERENCED;

    /** Deletes a dynamically registered client that nothing refers to, only while it is revoked. */
    private static final String DELETE_REVOKED_UNREFERENCED = "DELETE FROM oauth_client WHERE client_id = :id "
            + "AND reg_kind = :regKind AND revoked_at IS NOT NULL AND " + UNREFERENCED;

    /** The order in which the cleanup locks client rows: the order of their ids. */
    static final Comparator<String> CLIENT_LOCK_ORDER = Comparator.naturalOrder();

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public OAuthClientRepository(JdbcClient jdbc, SqlBuilder sql) {
        this.jdbc = jdbc;
        this.sql = sql;
    }

    public void insert(@Valid ClientRow client) {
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
                .query((rs, _) -> readRow(rs))
                .optional();
    }

    public List<ClientRow> findAllOrdered() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM oauth_client ORDER BY created_at DESC, client_id")
                .query((rs, _) -> readRow(rs))
                .list();
    }

    /**
     * The next {@code limit} clients after {@code after} (null: from the first), newest first and by id at the same time;
     * {@code liveOnly} keeps the clients that are not revoked.
     */
    public List<ClientRow> page(boolean liveOnly, @Nullable CreatedKey after, int limit) {
        StringBuilder statement = new StringBuilder("SELECT " + COLUMNS + " FROM oauth_client WHERE 1 = 1");
        if (liveOnly) {
            statement.append(" AND revoked_at IS NULL");
        }
        if (after != null) {
            statement.append(" AND (created_at < :afterAt OR (created_at = :afterAt AND client_id > :afterId))");
        }
        statement.append(" ORDER BY created_at DESC, client_id ASC");
        JdbcClient.StatementSpec spec = jdbc.sql(sql.applyLimit(statement.toString(), ":row_count"))
                .param("row_count", limit);
        if (after != null) {
            spec = spec.param("afterAt", UtcTime.toDb(after.createdAt())).param("afterId", after.id());
        }
        return spec.query((rs, _) -> readRow(rs)).list();
    }

    /** How many clients there are, and how many of them are not revoked. */
    public Totals totals() {
        return jdbc.sql("SELECT COUNT(*) AS total, COALESCE(SUM(CASE WHEN revoked_at IS NULL THEN 1 ELSE 0 END), 0) AS live "
                + "FROM oauth_client")
                .query((rs, _) -> new Totals(rs.getLong("total"), rs.getLong("live"))).single();
    }

    /** A number of rows and how many of them are live. */
    public record Totals(long total, long live) {
    }

    /** The clients of the ids, in no particular order; an id that names none is left out. */
    public List<ClientRow> findByClientIds(@Nullable List<String> clientIds) {
        if (clientIds == null || clientIds.isEmpty()) {
            return List.of();
        }
        Set<String> allowed = Set.copyOf(clientIds);
        List<ClientRow> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(allowed)) {
            out.addAll(jdbc.sql("SELECT " + COLUMNS + " FROM oauth_client WHERE client_id IN (:ids)")
                    .param("ids", chunk)
                    .query((rs, _) -> readRow(rs))
                    .list());
        }
        return List.copyOf(out);
    }

    /** The number of dynamically registered clients that are not revoked. */
    public long countLiveDynamic() {
        return jdbc.sql("SELECT COUNT(*) FROM oauth_client WHERE reg_kind = :regKind AND revoked_at IS NULL")
                .param("regKind", OAuthRegistrationKind.DCR.name())
                .query(Long.class)
                .single();
    }

    /**
     * Deletes up to {@code batchSize} dynamically registered clients, oldest first, that were registered before
     * {@code cutoff} and that no authorization code and no token family refers to (any more: the cleanup of codes and
     * families runs first, in a transaction of its own). Manually registered clients are never deleted.
     *
     * <p>The batch is chosen without locks; each client is then handled on its own, in the order of
     * {@link #CLIENT_LOCK_ORDER}. A live client is locked first ({@link #lockLive}), and a statement of its own then reads its
     * references and deletes it: a consent or a code exchange locks the live client row before it writes a code or a family
     * for it, so it either committed before and its row keeps the client, or waits and then finds the client gone. A client
     * that is not live (revoked) gets no new code or family (both need it live), so it is deleted while its references, as
     * committed when its revocation committed, are none. The client row comes before the family rows, as in the owner's
     * revocation of a client.
     *
     * @return the number of deleted clients
     */
    public int deleteUnusedDynamic(Instant cutoff, int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        String selectSql = sql.applyLimit("SELECT client_id FROM oauth_client "
                + "WHERE reg_kind = :regKind AND created_at < :cutoff AND " + UNREFERENCED
                + " ORDER BY created_at ASC, client_id ASC", ":row_count");
        List<String> clientIds = jdbc.sql(selectSql)
                .param("regKind", OAuthRegistrationKind.DCR.name())
                .param("cutoff", UtcTime.toDb(cutoff))
                .param("row_count", batchSize)
                .query((rs, _) -> rs.getString(1))
                .list();
        int deleted = 0;
        for (String clientId : clientIds.stream().sorted(CLIENT_LOCK_ORDER).toList()) {
            // a live client: locked, then its references read by the statement after the lock; one that is no longer live:
            // only while it is revoked (a client that is gone deletes nothing)
            String delete = lockLive(clientId) ? DELETE_UNREFERENCED : DELETE_REVOKED_UNREFERENCED;
            deleted += jdbc.sql(delete)
                    .param("id", clientId)
                    .param("regKind", OAuthRegistrationKind.DCR.name())
                    .update();
        }
        return deleted;
    }

    /**
     * Immediately deletes up to {@code batchSize} dynamically registered clients that have never been issued an
     * authorization code or token family, clearing any pending consents for those clients first under the client lock.
     */
    public int deleteUnusedDynamicImmediate(int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        String selectSql = sql.applyLimit("SELECT client_id FROM oauth_client "
                + "WHERE reg_kind = :regKind AND " + UNUSED_FOR_IMMEDIATE_PRUNE
                + " ORDER BY created_at ASC, client_id ASC", ":row_count");
        List<String> clientIds = jdbc.sql(selectSql)
                .param("regKind", OAuthRegistrationKind.DCR.name())
                .param("row_count", batchSize)
                .query((rs, _) -> rs.getString(1))
                .list();
        int deleted = 0;
        for (String clientId : clientIds.stream().sorted(CLIENT_LOCK_ORDER).toList()) {
            boolean lockedLive = lockLive(clientId);
            jdbc.sql("DELETE FROM oauth_pending_consent WHERE client_id = :id "
                    + "AND NOT EXISTS (SELECT 1 FROM oauth_auth_code WHERE oauth_auth_code.client_id = :id) "
                    + "AND NOT EXISTS (SELECT 1 FROM oauth_token_family WHERE oauth_token_family.client_id = :id)")
                    .param("id", clientId)
                    .update();
            String delete = lockedLive ? DELETE_UNREFERENCED : DELETE_REVOKED_UNREFERENCED;
            deleted += jdbc.sql(delete)
                    .param("id", clientId)
                    .param("regKind", OAuthRegistrationKind.DCR.name())
                    .update();
        }
        return deleted;
    }

    public boolean revoke(String clientId, Instant revokedAt, String revokedBy) {
        // the end is never before the beginning: the clock may have been set back in between
        return jdbc.sql("UPDATE oauth_client SET revoked_at = CASE WHEN created_at > :at THEN created_at ELSE :at END, revoked_by = :by "
                + "WHERE client_id = :id AND revoked_at IS NULL")
                .param("at", UtcTime.toDb(revokedAt))
                .param("by", revokedBy)
                .param("id", clientId)
                .update() == 1;
    }

    /**
     * Updates the display name and redirect URIs of a live manually registered client; dynamically registered, revoked,
     * or missing clients are not updated.
     */
    public boolean updateMetadata(String clientId, String clientName, JsonDocument redirectUrisJson) {
        return jdbc.sql("UPDATE oauth_client SET client_name = :clientName, redirect_uris_json = :redirectUrisJson "
                + "WHERE client_id = :clientId AND reg_kind = :regKind AND revoked_at IS NULL")
                .param("clientName", clientName)
                .param("redirectUrisJson", redirectUrisJson.text())
                .param("clientId", clientId)
                .param("regKind", OAuthRegistrationKind.MANUAL.name())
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
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                rs.getString("created_by"),
                UtcTime.read(rs, "revoked_at"),
                rs.getString("revoked_by"));
    }
}
