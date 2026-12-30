// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.OAuthRefreshToken;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;

/**
 * Plain ANSI SQL persistence for {@code oauth_token_family} and single-use rotating {@code oauth_refresh_token} rows.
 */
@Repository
@RequiredArgsConstructor
public class OAuthTokenRepository {

    public record PruneResult(int deletedFamilies, int deletedTokens) {
    }

    /** A token family and whether it still holds a refresh token that was not used (rotated) yet. */
    public record FamilyOfLiveClient(OAuthTokenFamily family, boolean refreshable) {
    }

    /** Server-side filters for the OAuth connections tab (any null field is ignored). */
    public record FamilyFilter(boolean liveOnly, @Nullable String clientId, @Nullable String authorId,
            @Nullable String projectId, @Nullable Instant refreshedAfter) {
    }

    /**
     * The one order in which a path that changes several family rows locks them: by the characters of the family id
     * ({@code String.compareTo}), each row with a statement of its own, so the order does not depend on the plan the
     * database chooses or on its collation. The pruning, the revocation of the families of a client and the ending of
     * the connections without a refresh token follow it, so they never hold rows another one waits for.
     */
    public static final Comparator<String> FAMILY_LOCK_ORDER = Comparator.naturalOrder();

    private static final String FAMILY_COLUMNS = "family_id, client_id, author_id, resource_uri, granted_scopes, "
            + "approved_by, created_at, refreshed_at, expires_at, revoked_at, revoked_by, revocation_reason";

    /** {@link #FAMILY_COLUMNS} qualified with the alias {@code f} of the family in the statements that also read other tables. */
    private static final String FAMILY_COLUMNS_OF_F = "f.family_id, f.client_id, f.author_id, f.resource_uri, "
            + "f.granted_scopes, f.approved_by, f.created_at, f.refreshed_at, f.expires_at, f.revoked_at, f.revoked_by, "
            + "f.revocation_reason";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public void insertFamily(OAuthTokenFamily family) {
        String reason = family.revocationReason() == null ? null : family.revocationReason().name();
        jdbc.sql("INSERT INTO oauth_token_family (" + FAMILY_COLUMNS + ") VALUES (:familyId, :clientId, :authorId, "
                + ":resourceUri, :grantedScopes, :approvedBy, :createdAt, :refreshedAt, :expiresAt, :revokedAt, "
                + ":revokedBy, :reason)")
                .param("familyId", family.familyId())
                .param("clientId", family.clientId())
                .param("authorId", family.authorId().value())
                .param("resourceUri", family.resourceUri())
                .param("grantedScopes", family.grantedScopes())
                .param("approvedBy", family.approvedBy())
                .param("createdAt", UtcTime.toDb(family.createdAt()))
                .param("refreshedAt", UtcTime.toDb(family.refreshedAt()))
                .param("expiresAt", UtcTime.toDb(family.expiresAt()))
                .param("revokedAt", UtcTime.toDb(family.revokedAt()))
                .param("revokedBy", family.revokedBy())
                .param("reason", reason)
                .update();
    }

    public void insertRefreshToken(OAuthRefreshToken token) {
        jdbc.sql("INSERT INTO oauth_refresh_token (token_hash, family_id, issued_at, rotated_at) "
                + "VALUES (:tokenHash, :familyId, :issuedAt, :rotatedAt)")
                .param("tokenHash", token.tokenHash())
                .param("familyId", token.familyId())
                .param("issuedAt", UtcTime.toDb(token.issuedAt()))
                .param("rotatedAt", UtcTime.toDb(token.rotatedAt()))
                .update();
    }

    public Optional<OAuthTokenFamily> findFamily(String familyId) {
        return jdbc.sql("SELECT " + FAMILY_COLUMNS + " FROM oauth_token_family WHERE family_id = :id")
                .param("id", familyId)
                .query((rs, _) -> readFamily(rs))
                .optional();
    }

    public Optional<OAuthRefreshToken> findRefreshToken(String tokenHash) {
        return jdbc.sql("SELECT token_hash, family_id, issued_at, rotated_at FROM oauth_refresh_token "
                + "WHERE token_hash = :hash")
                .param("hash", tokenHash)
                .query((rs, _) -> readToken(rs))
                .optional();
    }

    public List<OAuthTokenFamily> findAllFamiliesOrdered() {
        return jdbc.sql("SELECT " + FAMILY_COLUMNS + " FROM oauth_token_family "
                + "ORDER BY created_at DESC, family_id")
                .query((rs, _) -> readFamily(rs))
                .list();
    }

    /** A family that is not revoked, not expired at {@code :now} and whose client is not revoked. */
    private static final String LIVE_FAMILY = "f.revoked_at IS NULL AND f.expires_at > :now AND EXISTS (SELECT 1 "
            + "FROM oauth_client c WHERE c.client_id = f.client_id AND c.revoked_at IS NULL)";

    /**
     * The next {@code limit} families after {@code after} (null: from the first), newest first and by id at the same time;
     * {@code liveOnly} keeps the families that can still be used at {@code now} (not revoked, not expired, their client not
     * revoked).
     */
    public List<OAuthTokenFamily> familyPage(boolean liveOnly, Instant now, @Nullable CreatedKey after, int limit) {
        return familyPageFiltered(new FamilyFilter(liveOnly, null, null, null, null), now, after, limit);
    }

    private static final String OF_CLIENT = " AND f.client_id = :clientId";
    private static final String OF_AUTHOR = " AND f.author_id = :authorId";
    /** The author of the family holds a permission of the project that is neither taken back nor expired at {@code :now}. */
    private static final String OF_PROJECT = " AND EXISTS (SELECT 1 FROM session_grant g WHERE g.author_id = f.author_id"
            + " AND g.project_id = :projectId AND g.revoked_at IS NULL AND (g.expires_at IS NULL OR g.expires_at > :now))";
    private static final String REFRESHED_SINCE = " AND f.refreshed_at >= :refreshedAfter";

    /**
     * What a filter asks for. Each case has fixed statements of its own, so no condition is switched off by a parameter and the
     * database can plan and use an index for each condition that is there.
     */
    private record Shape(boolean liveOnly, boolean ofClient, boolean ofAuthor, boolean ofProject, boolean refreshedSince) {

        static Shape of(FamilyFilter filter) {
            return new Shape(filter.liveOnly(), isGiven(filter.clientId()), isGiven(filter.authorId()),
                    isGiven(filter.projectId()), filter.refreshedAfter() != null);
        }

        private static boolean isGiven(@Nullable String value) {
            return value != null && !value.isEmpty();
        }
    }

    /** The statements of one shape: the first page, a page after another one, and the count. */
    private record FamilyStatements(String first, String next, String count) {
    }

    private static final Map<Shape, FamilyStatements> FAMILY_STATEMENTS = familyStatements();

    private static Map<Shape, FamilyStatements> familyStatements() {
        boolean[] either = {false, true};
        Map<Shape, FamilyStatements> statements = new HashMap<>();
        for (boolean liveOnly : either) {
            for (boolean ofClient : either) {
                for (boolean ofAuthor : either) {
                    for (boolean ofProject : either) {
                        for (boolean refreshedSince : either) {
                            Shape shape = new Shape(liveOnly, ofClient, ofAuthor, ofProject, refreshedSince);
                            statements.put(shape, statements(shape));
                        }
                    }
                }
            }
        }
        return Map.copyOf(statements);
    }

    private static FamilyStatements statements(Shape shape) {
        String conditions = (shape.liveOnly() ? " AND " + LIVE_FAMILY : "") + (shape.ofClient() ? OF_CLIENT : "")
                + (shape.ofAuthor() ? OF_AUTHOR : "") + (shape.ofProject() ? OF_PROJECT : "")
                + (shape.refreshedSince() ? REFRESHED_SINCE : "");
        String from = " FROM oauth_token_family f WHERE 1 = 1" + conditions;
        String select = "SELECT " + FAMILY_COLUMNS_OF_F + from;
        String order = " ORDER BY f.created_at DESC, f.family_id ASC";
        return new FamilyStatements(select + order,
                select + " AND (f.created_at < :afterAt OR (f.created_at = :afterAt AND f.family_id > :afterId))" + order,
                "SELECT COUNT(*)" + from);
    }

    private static FamilyStatements statementsOf(FamilyFilter filter) {
        return Objects.requireNonNull(FAMILY_STATEMENTS.get(Shape.of(filter)), "no statement for this filter");
    }

    /**
     * Keyset-paged token families matching optional client, author, active project-grant, and last-refreshed filters.
     */
    public List<OAuthTokenFamily> familyPageFiltered(FamilyFilter filter, Instant now, @Nullable CreatedKey after,
            int limit) {
        FamilyStatements statements = statementsOf(filter);
        String statement = sql.applyLimit(after == null ? statements.first() : statements.next(), ":row_count");
        JdbcClient.StatementSpec spec = bind(jdbc.sql(statement).param("row_count", limit), filter, now);
        if (after != null) {
            spec = spec.param("afterAt", UtcTime.toDb(after.createdAt())).param("afterId", after.id());
        }
        return spec.query((rs, _) -> readFamily(rs)).list();
    }

    /** How many families match {@code filter}, over all its pages. */
    public long countFamiliesFiltered(FamilyFilter filter, Instant now) {
        String statement = statementsOf(filter).count();
        return bind(jdbc.sql(statement), filter, now).query(Long.class).single();
    }

    /** The values of the statements of a filter; a value whose condition the statement does not have is not used. */
    private static JdbcClient.StatementSpec bind(JdbcClient.StatementSpec spec, FamilyFilter filter, Instant now) {
        return spec.param("now", UtcTime.toDb(now))
                .param("clientId", filter.clientId())
                .param("authorId", filter.authorId())
                .param("projectId", filter.projectId())
                .param("refreshedAfter", UtcTime.toDb(filter.refreshedAfter()));
    }

    /** How many families there are, and how many of them can still be used at {@code now}. */
    public OAuthClientRepository.Totals familyTotals(Instant now) {
        return jdbc.sql("SELECT COUNT(*) AS total, COALESCE(SUM(CASE WHEN " + LIVE_FAMILY + " THEN 1 ELSE 0 END), 0) AS live "
                + "FROM oauth_token_family f")
                .param("now", UtcTime.toDb(now))
                .query((rs, _) -> new OAuthClientRepository.Totals(rs.getLong("total"), rs.getLong("live"))).single();
    }

    /** For each of the clients, how many of its families are not revoked and not expired at {@code now} (none: absent). */
    public Map<String, Long> countLiveFamiliesByClient(@Nullable List<String> clientIds, Instant now) {
        Map<String, Long> counts = new HashMap<>();
        if (clientIds == null || clientIds.isEmpty()) {
            return counts;
        }
        Object nowParam = UtcTime.toDb(now);
        for (List<String> chunk : InLists.chunks(clientIds)) {
            jdbc.sql("SELECT client_id, COUNT(*) AS live FROM oauth_token_family WHERE client_id IN (:ids) "
                    + "AND revoked_at IS NULL AND expires_at > :now GROUP BY client_id")
                    .param("ids", chunk)
                    .param("now", nowParam)
                    .query((rs, _) -> Map.entry(rs.getString("client_id"), rs.getLong("live")))
                    .list().forEach(row -> counts.put(row.getKey(), row.getValue()));
        }
        return counts;
    }

    public List<OAuthTokenFamily> findLiveFamilies(Instant now) {
        return jdbc.sql("SELECT " + FAMILY_COLUMNS + " FROM oauth_token_family "
                + "WHERE revoked_at IS NULL AND expires_at > :now ORDER BY refreshed_at DESC, family_id")
                .param("now", UtcTime.toDb(now))
                .query((rs, _) -> readFamily(rs))
                .list();
    }

    /**
     * The families of {@code familyIds} whose client is not revoked, in one statement per chunk of the ids; an unknown id and a
     * family of a revoked client give no row. Whether a family is itself still live is the caller's decision.
     */
    public List<FamilyOfLiveClient> findFamiliesOfLiveClients(Collection<String> familyIds) {
        return InLists.read(familyIds, chunk -> jdbc.sql("SELECT " + FAMILY_COLUMNS_OF_F
                + ", CASE WHEN EXISTS (SELECT 1 FROM oauth_refresh_token t WHERE t.family_id = f.family_id "
                + "AND t.rotated_at IS NULL) THEN 1 ELSE 0 END AS refreshable "
                + "FROM oauth_token_family f WHERE f.family_id IN (:ids) AND EXISTS (SELECT 1 FROM oauth_client c "
                + "WHERE c.client_id = f.client_id AND c.revoked_at IS NULL)")
                .param("ids", chunk)
                .query((rs, _) -> new FamilyOfLiveClient(readFamily(rs), rs.getInt("refreshable") == 1))
                .list());
    }

    /**
     * At most {@code limit} unrevoked families that have not expired at {@code now} and hold no unused refresh token, the
     * latest expiry first.
     */
    public List<OAuthTokenFamily> findLiveFamiliesWithoutRefreshToken(Instant now, int limit) {
        String select = sql.applyLimit("SELECT " + FAMILY_COLUMNS + " FROM oauth_token_family f "
                + "WHERE f.revoked_at IS NULL AND f.expires_at > :now AND NOT EXISTS (SELECT 1 FROM oauth_refresh_token t "
                + "WHERE t.family_id = f.family_id AND t.rotated_at IS NULL) "
                + "ORDER BY f.expires_at DESC, f.family_id ASC", ":row_count");
        return jdbc.sql(select)
                .param("now", UtcTime.toDb(now))
                .param("row_count", limit)
                .query((rs, _) -> readFamily(rs))
                .list();
    }

    /**
     * Atomically marks an unrotated refresh token as rotated, never before it was issued; returns true only for the single
     * winning caller.
     */
    public boolean markRefreshTokenRotated(String tokenHash, Instant rotatedAt) {
        return jdbc.sql("UPDATE oauth_refresh_token SET " + EndTime.ROTATED_SINCE_ISSUED
                + " WHERE token_hash = :hash AND rotated_at IS NULL")
                .param("at", UtcTime.toDb(rotatedAt))
                .param("hash", tokenHash)
                .update() == 1;
    }

    /**
     * Acquires a row lock on the token family while it remains unrevoked and unexpired, without modifying its
     * timestamps, so refresh-token rotation locks the parent family before the child token.
     */
    public boolean lockLiveFamily(String familyId, Instant now) {
        return jdbc.sql("UPDATE oauth_token_family SET refreshed_at = refreshed_at "
                + "WHERE family_id = :id AND revoked_at IS NULL AND expires_at > :now")
                .param("id", familyId)
                .param("now", UtcTime.toDb(now))
                .update() == 1;
    }

    /** Updates {@code refreshed_at} only while the family remains unrevoked and unexpired. */
    public boolean touchRefreshedFamily(String familyId, Instant refreshedAt) {
        return jdbc.sql("UPDATE oauth_token_family SET refreshed_at = :at "
                + "WHERE family_id = :id AND revoked_at IS NULL AND expires_at > :at")
                .param("at", UtcTime.toDb(refreshedAt))
                .param("id", familyId)
                .update() == 1;
    }

    /**
     * Brings the expiry of the family forward to {@code expiresAt} when it is later, and never extends it: a family that
     * has no refresh token left ends with its last access token.
     */
    public void capFamilyExpiry(String familyId, Instant expiresAt) {
        jdbc.sql("UPDATE oauth_token_family SET expires_at = :expiresAt "
                + "WHERE family_id = :id AND expires_at > :expiresAt")
                .param("expiresAt", UtcTime.toDb(expiresAt))
                .param("id", familyId)
                .update();
    }

    public boolean revokeFamily(String familyId, Instant revokedAt, String revokedBy, OAuthRevocationReason reason) {
        return jdbc.sql("UPDATE oauth_token_family SET " + EndTime.REVOKED_SINCE_CREATED
                + ", revoked_by = :by, "
                + "revocation_reason = :reason WHERE family_id = :id AND revoked_at IS NULL")
                .param("at", UtcTime.toDb(revokedAt))
                .param("by", revokedBy)
                .param("reason", reason.name())
                .param("id", familyId)
                .update() == 1;
    }

    /**
     * Revokes every unrevoked family of a client, one row at a time in the order of {@link #FAMILY_LOCK_ORDER}, and
     * answers how many it revoked. A family that another path revoked or removed meanwhile is skipped.
     */
    public int revokeLiveFamiliesForClient(String clientId, Instant revokedAt, String revokedBy,
            OAuthRevocationReason reason) {
        List<String> familyIds = jdbc.sql("SELECT family_id FROM oauth_token_family "
                + "WHERE client_id = :clientId AND revoked_at IS NULL")
                .param("clientId", clientId)
                .query((rs, _) -> rs.getString(1))
                .list();
        int revoked = 0;
        for (String familyId : familyIds.stream().sorted(FAMILY_LOCK_ORDER).toList()) {
            if (revokeFamily(familyId, revokedAt, revokedBy, reason)) {
                revoked++;
            }
        }
        return revoked;
    }

    /**
     * Revokes every unrevoked, unexpired token family in canonical {@link #FAMILY_LOCK_ORDER}.
     */
    public int revokeAllLiveFamilies(Instant now, String revokedBy, OAuthRevocationReason reason) {
        List<String> familyIds = jdbc.sql("SELECT family_id FROM oauth_token_family "
                + "WHERE revoked_at IS NULL AND expires_at > :now")
                .param("now", UtcTime.toDb(now))
                .query((rs, _) -> rs.getString(1))
                .list();
        int revoked = 0;
        for (String familyId : familyIds.stream().sorted(FAMILY_LOCK_ORDER).toList()) {
            if (revokeFamily(familyId, now, revokedBy, reason)) {
                revoked++;
            }
        }
        return revoked;
    }

    /**
     * Removes at most {@code batchSize} families (with their refresh tokens) that were revoked, or expired unrevoked,
     * before {@code cutoff}. The batch is chosen without locks; each family is then removed with statements of its own
     * in the order of {@link #FAMILY_LOCK_ORDER}, and only while it still qualifies (a family revoked meanwhile is kept
     * for its retention).
     */
    public PruneResult pruneExpiredAndRevoked(Instant cutoff, int batchSize) {
        if (batchSize <= 0) {
            return new PruneResult(0, 0);
        }
        String selectSql = sql.applyLimit("SELECT family_id FROM oauth_token_family "
                + "WHERE (revoked_at IS NOT NULL AND revoked_at < :cutoff) "
                + "OR (revoked_at IS NULL AND expires_at < :cutoff) "
                + "ORDER BY expires_at ASC, family_id ASC", ":row_count");
        List<String> familyIds = jdbc.sql(selectSql)
                .param("cutoff", UtcTime.toDb(cutoff))
                .param("row_count", batchSize)
                .query((rs, _) -> rs.getString(1))
                .list();
        if (familyIds.isEmpty()) {
            return new PruneResult(0, 0);
        }
        int deletedTokens = 0;
        int deletedFamilies = 0;
        Object cutoffParam = UtcTime.toDb(cutoff);
        for (String familyId : familyIds.stream().sorted(FAMILY_LOCK_ORDER).toList()) {
            // Lock and re-verify the parent family row in canonical FAMILY_LOCK_ORDER before touching child tokens:
            // if a concurrent revocation moved the family into its retention window, neither tokens nor family are deleted.
            int locked = jdbc.sql("UPDATE oauth_token_family SET expires_at = expires_at "
                    + "WHERE family_id = :id "
                    + "AND ((revoked_at IS NOT NULL AND revoked_at < :cutoff) "
                    + "OR (revoked_at IS NULL AND expires_at < :cutoff))")
                    .param("id", familyId)
                    .param("cutoff", cutoffParam)
                    .update();
            if (locked == 0) {
                continue;
            }
            deletedTokens += jdbc.sql("DELETE FROM oauth_refresh_token WHERE family_id = :id")
                    .param("id", familyId)
                    .update();
            deletedFamilies += jdbc.sql("DELETE FROM oauth_token_family WHERE family_id = :id")
                    .param("id", familyId)
                    .update();
        }
        return new PruneResult(deletedFamilies, deletedTokens);
    }

    private static OAuthTokenFamily readFamily(ResultSet rs) throws SQLException {
        String reason = rs.getString("revocation_reason");
        return new OAuthTokenFamily(
                rs.getString("family_id"),
                rs.getString("client_id"),
                AuthorId.of(rs.getString("author_id")),
                rs.getString("resource_uri"),
                rs.getString("granted_scopes"),
                rs.getString("approved_by"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "refreshed_at")),
                Objects.requireNonNull(UtcTime.read(rs, "expires_at")),
                UtcTime.read(rs, "revoked_at"),
                rs.getString("revoked_by"),
                reason == null ? null : OAuthRevocationReason.valueOf(reason));
    }

    private static OAuthRefreshToken readToken(ResultSet rs) throws SQLException {
        return new OAuthRefreshToken(
                rs.getString("token_hash"),
                rs.getString("family_id"),
                Objects.requireNonNull(UtcTime.read(rs, "issued_at")),
                UtcTime.read(rs, "rotated_at"));
    }
}
