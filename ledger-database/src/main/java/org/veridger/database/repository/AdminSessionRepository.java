// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.validation.annotation.Validated;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.validation.Between;

/**
 * Plain ANSI SQL persistence for admin-web persistent session policy, active/revoked session families, and single-use
 * hashed refresh tokens.
 */
@Repository
@Validated
@RequiredArgsConstructor
public class AdminSessionRepository {

    /** The shortest session of the console, in minutes. */
    public static final long MIN_TTL_MINUTES = 15;
    /** The longest one (30 days). */
    public static final long MAX_TTL_MINUTES = 43_200;

    public record PolicyRow(int ttlMinutes, @Nullable String updatedBy, @Nullable Instant updatedAt) {
    }

    /**
     * One session family. {@code credentialBinding} is the one-way digest of the credential the family signed in with
     * (none for a passkey family and for the families written before the column existed).
     */
    public record FamilyRow(String familyId, String ownerIdentity, String principalName,
            AdminSignInMethod signInMethod, @Nullable String credentialBinding, @Nullable String clientFamily,
            @Nullable String clientHash, Instant createdAt, Instant lastSeenAt, Instant expiresAt,
            @Nullable Instant revokedAt, @Nullable String revokedBy,
            @Nullable AdminSessionRevocationReason revocationReason) {
    }

    public record TokenRow(String tokenHash, String familyId, Instant issuedAt, @Nullable Instant rotatedAt) {
    }

    public record PruneResult(int deletedFamilies, int deletedTokens) {
    }

    /** Canonical ascending order in which a change of several families locks their {@code admin_session_family} rows. */
    public static final Comparator<String> FAMILY_LOCK_ORDER = Comparator.naturalOrder();

    private record UnrotatedToken(String familyId, String tokenHash) {
    }

    private static final String FAMILY_COLUMNS = "family_id, owner_identity, principal_name, sign_in_method, "
            + "credential_binding, client_family, client_hash, created_at, last_seen_at, expires_at, revoked_at, revoked_by, "
            + "revocation_reason";

    private final JdbcClient jdbc;
    private final SqlBuilder sql;

    public PolicyRow readPolicy() {
        return jdbc.sql("SELECT ttl_minutes, updated_by, updated_at FROM admin_session_policy WHERE id = 1")
                .query((rs, _) -> new PolicyRow(rs.getInt("ttl_minutes"), rs.getString("updated_by"),
                        UtcTime.read(rs, "updated_at")))
                .single();
    }

    public void updatePolicy(@Between(min = MIN_TTL_MINUTES, max = MAX_TTL_MINUTES, path = "ttlValue") long ttlMinutes,
            @Nullable String updatedBy, @Nullable Instant updatedAt) {
        jdbc.sql("UPDATE admin_session_policy SET ttl_minutes = :ttl, updated_by = :by, updated_at = :at WHERE id = 1")
                .param("ttl", ttlMinutes).param("by", updatedBy).param("at", UtcTime.toDb(updatedAt)).update();
    }

    /**
     * Sets the policy only while its lifetime is still {@code expectedTtlMinutes}, the one the caller read: the row count
     * decides a race of two changes (a change that commits first makes the other update no row). Returns whether the row
     * changed.
     */
    public boolean updatePolicyIf(int expectedTtlMinutes,
            @Between(min = MIN_TTL_MINUTES, max = MAX_TTL_MINUTES, path = "ttlValue") long ttlMinutes, String updatedBy,
            Instant updatedAt) {
        return jdbc.sql("UPDATE admin_session_policy SET ttl_minutes = :ttl, updated_by = :by, updated_at = :at "
                + "WHERE id = 1 AND ttl_minutes = :expected")
                .param("ttl", ttlMinutes).param("by", updatedBy).param("at", UtcTime.toDb(updatedAt))
                .param("expected", expectedTtlMinutes).update() == 1;
    }

    /** The salt of this installation for the credential digests, empty until it is first set. */
    public Optional<String> readCredentialSalt() {
        return jdbc.sql("SELECT credential_salt FROM admin_session_policy WHERE id = 1")
                .query((rs, _) -> Optional.ofNullable(rs.getString("credential_salt"))).single();
    }

    /**
     * Sets the salt of this installation only while none is set, so it is written once: of two servers that set it at the
     * same moment, the later update changes no row and both then read the first one's. Returns whether the row changed.
     */
    public boolean setCredentialSaltIfAbsent(String salt) {
        return jdbc.sql("UPDATE admin_session_policy SET credential_salt = :salt WHERE id = 1 AND credential_salt IS NULL")
                .param("salt", salt).update() == 1;
    }

    /**
     * Lowers the stored expiry of one session family to {@code expiresAt} when it is later; an earlier expiry is kept, so the
     * stored expiry never moves later. Returns whether the row changed.
     */
    public boolean capExpiry(String familyId, Instant expiresAt) {
        return jdbc.sql("UPDATE admin_session_family SET expires_at = :cap WHERE family_id = :id AND expires_at > :cap")
                .param("cap", UtcTime.toDb(expiresAt)).param("id", familyId).update() == 1;
    }

    public void insertFamily(FamilyRow family) {
        jdbc.sql("INSERT INTO admin_session_family (" + FAMILY_COLUMNS + ") VALUES (:familyId, :ownerIdentity, "
                + ":principalName, :signInMethod, :credentialBinding, :clientFamily, :clientHash, :createdAt, "
                + ":lastSeenAt, :expiresAt, :revokedAt, :revokedBy, :reason)")
                .param("familyId", family.familyId()).param("ownerIdentity", family.ownerIdentity())
                .param("principalName", family.principalName()).param("signInMethod", family.signInMethod().name())
                .param("credentialBinding", family.credentialBinding())
                .param("clientFamily", family.clientFamily()).param("clientHash", family.clientHash())
                .param("createdAt", UtcTime.toDb(family.createdAt()))
                .param("lastSeenAt", UtcTime.toDb(family.lastSeenAt()))
                .param("expiresAt", UtcTime.toDb(family.expiresAt()))
                .param("revokedAt", UtcTime.toDb(family.revokedAt())).param("revokedBy", family.revokedBy())
                .param("reason", family.revocationReason() == null ? null : family.revocationReason().name()).update();
    }

    public void insertToken(TokenRow token) {
        jdbc.sql("INSERT INTO admin_session_token (token_hash, family_id, issued_at, rotated_at) "
                + "VALUES (:tokenHash, :familyId, :issuedAt, :rotatedAt)")
                .param("tokenHash", token.tokenHash()).param("familyId", token.familyId())
                .param("issuedAt", UtcTime.toDb(token.issuedAt())).param("rotatedAt", UtcTime.toDb(token.rotatedAt()))
                .update();
    }

    public Optional<FamilyRow> findFamily(String familyId) {
        return jdbc.sql("SELECT " + FAMILY_COLUMNS + " FROM admin_session_family WHERE family_id = :id")
                .param("id", familyId).query((rs, _) -> readFamily(rs)).optional();
    }

    public Optional<TokenRow> findToken(String tokenHash) {
        return jdbc.sql("SELECT token_hash, family_id, issued_at, rotated_at FROM admin_session_token "
                + "WHERE token_hash = :hash")
                .param("hash", tokenHash).query((rs, _) -> readToken(rs)).optional();
    }

    /**
     * Locks the row of a token until the transaction ends while it is not rotated (a write of nothing, as the counters are
     * locked) and answers whether it was not rotated. A restore that rotates it waits for the lock, and a lock taken after a
     * rotation committed finds the token rotated.
     */
    public boolean lockUnrotatedToken(String tokenHash) {
        return jdbc.sql("UPDATE admin_session_token SET rotated_at = NULL "
                + "WHERE token_hash = :hash AND rotated_at IS NULL")
                .param("hash", tokenHash).update() == 1;
    }

    /** Atomically marks an unrotated token as rotated; returns true only for the single winner. */
    public boolean markTokenRotated(String tokenHash, Instant rotatedAt) {
        return jdbc.sql("UPDATE admin_session_token SET rotated_at = :at "
                + "WHERE token_hash = :hash AND rotated_at IS NULL")
                .param("at", UtcTime.toDb(rotatedAt)).param("hash", tokenHash).update() == 1;
    }

    /**
     * Updates {@code last_seen_at} and acquires a row lock only while the session family remains live and unexpired;
     * returning {@code false} signals concurrent revocation or expiry.
     */
    public boolean touchFamily(String familyId, Instant lastSeenAt) {
        return jdbc.sql("UPDATE admin_session_family SET last_seen_at = :at "
                + "WHERE family_id = :id AND revoked_at IS NULL AND expires_at > :at")
                .param("at", UtcTime.toDb(lastSeenAt)).param("id", familyId).update() == 1;
    }

    public boolean revokeFamily(String familyId, Instant revokedAt, String revokedBy,
            AdminSessionRevocationReason reason) {
        Objects.requireNonNull(reason, "reason");
        try { java.nio.file.Files.writeString(java.nio.file.Path.of(System.getProperty("java.io.tmpdir"), "session-ends.log"), java.time.Instant.now() + " REVOKE " + familyId + " " + reason + " " + StackWalker.getInstance().walk(f -> f.skip(1).filter(x -> x.getClassName().startsWith("org.veridger")).limit(8).map(x -> x.getMethodName()).toList()) + "\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        return jdbc.sql("UPDATE admin_session_family SET " + EndTime.REVOKED_SINCE_CREATED
                + ", revoked_by = :by, "
                + "revocation_reason = :reason WHERE family_id = :id AND revoked_at IS NULL")
                .param("at", UtcTime.toDb(revokedAt)).param("by", revokedBy).param("reason", reason.name())
                .param("id", familyId).update() == 1;
    }

    public int revokeAllLive(Instant revokedAt, String revokedBy, AdminSessionRevocationReason reason) {
        Objects.requireNonNull(reason, "reason");
        List<String> familyIds = jdbc.sql("SELECT family_id FROM admin_session_family "
                + "WHERE revoked_at IS NULL AND expires_at > :at")
                .param("at", UtcTime.toDb(revokedAt))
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

    public int revokeLiveByMethod(AdminSignInMethod signInMethod, Instant revokedAt, String revokedBy,
            AdminSessionRevocationReason reason) {
        Objects.requireNonNull(signInMethod, "signInMethod");
        Objects.requireNonNull(reason, "reason");
        List<String> familyIds = jdbc.sql("SELECT family_id FROM admin_session_family "
                + "WHERE sign_in_method = :method AND revoked_at IS NULL AND expires_at > :at")
                .param("method", signInMethod.name())
                .param("at", UtcTime.toDb(revokedAt))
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

    public List<FamilyRow> findLiveFamilies(Instant now) {
        return jdbc.sql("SELECT " + FAMILY_COLUMNS + " FROM admin_session_family "
                + "WHERE revoked_at IS NULL AND expires_at > :now ORDER BY last_seen_at DESC, family_id")
                .param("now", UtcTime.toDb(now)).query((rs, _) -> readFamily(rs)).list();
    }

    /**
     * Deletes up to {@code batchSize} expired or revoked session families strictly older than {@code cutoff}, along with
     * their child token rows. Active families and rows within the retention grace period are preserved.
     */
    public PruneResult pruneExpiredAndRevoked(Instant cutoff, int batchSize) {
        if (batchSize <= 0) {
            return new PruneResult(0, 0);
        }
        String selectSql = sql.applyLimit("SELECT family_id FROM admin_session_family "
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
        List<String> orderedFamilyIds = familyIds.stream().sorted(FAMILY_LOCK_ORDER).toList();
        Set<String> skipFamilies = new HashSet<>();
        Set<String> lockedTokens = new HashSet<>();
        List<UnrotatedToken> unrotated = findUnrotatedTokens(orderedFamilyIds);
        unrotated.sort(Comparator.comparing(UnrotatedToken::tokenHash));
        for (UnrotatedToken token : unrotated) {
            if (lockUnrotatedToken(token.tokenHash())) {
                lockedTokens.add(token.tokenHash());
            } else {
                skipFamilies.add(token.familyId());
            }
        }
        List<String> remainingFamilyIds = orderedFamilyIds.stream()
                .filter(id -> !skipFamilies.contains(id))
                .toList();
        for (UnrotatedToken token : findUnrotatedTokens(remainingFamilyIds)) {
            if (!lockedTokens.contains(token.tokenHash())) {
                skipFamilies.add(token.familyId());
            }
        }
        int deletedTokens = 0;
        int deletedFamilies = 0;
        Object cutoffParam = UtcTime.toDb(cutoff);
        for (String familyId : orderedFamilyIds) {
            if (skipFamilies.contains(familyId)) {
                continue;
            }
            int locked = jdbc.sql("UPDATE admin_session_family SET expires_at = expires_at "
                    + "WHERE family_id = :id "
                    + "AND ((revoked_at IS NOT NULL AND revoked_at < :cutoff) "
                    + "OR (revoked_at IS NULL AND expires_at < :cutoff))")
                    .param("id", familyId)
                    .param("cutoff", cutoffParam)
                    .update();
            if (locked == 0) {
                continue;
            }
            deletedTokens += jdbc.sql("DELETE FROM admin_session_token WHERE family_id = :id")
                    .param("id", familyId)
                    .update();
            deletedFamilies += jdbc.sql("DELETE FROM admin_session_family WHERE family_id = :id")
                    .param("id", familyId)
                    .update();
        }
        return new PruneResult(deletedFamilies, deletedTokens);
    }

    private List<UnrotatedToken> findUnrotatedTokens(List<String> familyIds) {
        List<UnrotatedToken> out = new ArrayList<>();
        for (List<String> chunk : InLists.chunks(familyIds)) {
            out.addAll(jdbc.sql("SELECT family_id, token_hash FROM admin_session_token "
                    + "WHERE family_id IN (:ids) AND rotated_at IS NULL")
                    .param("ids", chunk)
                    .query((rs, _) -> new UnrotatedToken(rs.getString("family_id"), rs.getString("token_hash")))
                    .list());
        }
        return out;
    }

    private static FamilyRow readFamily(ResultSet rs) throws SQLException {
        String reason = rs.getString("revocation_reason");
        return new FamilyRow(rs.getString("family_id"), rs.getString("owner_identity"),
                rs.getString("principal_name"), AdminSignInMethod.valueOf(rs.getString("sign_in_method")),
                rs.getString("credential_binding"),
                rs.getString("client_family"), rs.getString("client_hash"),
                Objects.requireNonNull(UtcTime.read(rs, "created_at")),
                Objects.requireNonNull(UtcTime.read(rs, "last_seen_at")),
                Objects.requireNonNull(UtcTime.read(rs, "expires_at")),
                UtcTime.read(rs, "revoked_at"), rs.getString("revoked_by"),
                reason == null ? null : AdminSessionRevocationReason.valueOf(reason));
    }

    private static TokenRow readToken(ResultSet rs) throws SQLException {
        return new TokenRow(rs.getString("token_hash"), rs.getString("family_id"),
                Objects.requireNonNull(UtcTime.read(rs, "issued_at")),
                UtcTime.read(rs, "rotated_at"));
    }
}
