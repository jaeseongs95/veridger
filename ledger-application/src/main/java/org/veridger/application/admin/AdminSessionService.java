// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdminSessionRepository.FamilyRow;
import org.veridger.database.repository.AdminSessionRepository.PolicyRow;
import org.veridger.database.repository.AdminSessionRepository.TokenRow;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSessionTtlUnit;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.rule.OwnerAction;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.VisibleText;

/**
 * Manages configurable absolute expiration policies, server-revocable admin session families, and single-use rotating
 * persistent tokens with reuse-detection and coarse client-fingerprint binding.
 *
 * <p>The order of the locks: an owner's operation on the sessions ({@link #updatePolicy}, {@link #revokeAll},
 * {@link #revokeFamily(String, OwnerIdentity)}) writes its audit row first, which takes the row of the counter
 * {@code OWNER_AUDIT} until the transaction ends, and only then the policy row and the family rows, as the owner's
 * operations on the passkeys do (closing or resetting a passkey revokes the passkey families after its audit row, see
 * {@code PasskeyService}). Two operations that lock several family rows therefore never run side by side, so the order of
 * those rows cannot cross. A sign-in, a touch and a sign-out lock one family row and no counter; a restore locks its token row
 * and then its family row, and no counter. Every revocation that the server makes itself takes the counter first too, before
 * the family row: the revocation of a compromised family (another client, a token used again), the revocation of a family
 * whose sign-in changed on a restore, and the revocation of every family of another sign-in when the server starts
 * ({@link #revokeFamiliesOfOtherSignIns}). A revocation of one family takes its audit number first
 * ({@link OwnerAuditWriter#recordFirstIf}) and then revokes the family by a conditional update; it writes its audit row only
 * when it revoked the family (a family that another path, a sign-out or the owner, revoked at that moment leaves the number
 * unused). A restore that finds its token already rotated holds no family row when it revokes, because it locks its token row
 * before the family row.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class AdminSessionService {

    /** Default session lifetime: 1 day (1440 minutes). */
    public static final int DEFAULT_TTL_MINUTES = 1440;
    /** Minimum allowed session lifetime: 15 minutes. */
    public static final long MIN_TTL_MINUTES = AdminSessionRepository.MIN_TTL_MINUTES;
    /** Maximum allowed session lifetime: 30 days (43200 minutes). */
    public static final long MAX_TTL_MINUTES = AdminSessionRepository.MAX_TTL_MINUTES;
    /** Short grace period for concurrent same-client requests hitting a just-rotated token. */
    public static final Duration ROTATION_GRACE = Duration.ofSeconds(5);
    /** Minimum interval between persisting {@code last_seen_at} updates on active sessions. */
    static final Duration LAST_SEEN_TOUCH_INTERVAL = Duration.ofSeconds(60);
    /** Default retention period after expiry or revocation before session records may be pruned. */
    public static final Duration DEFAULT_RETENTION = Duration.ofDays(30);
    /** Minimum allowed retention grace period to preserve auditability and recent reuse detection. */
    public static final Duration MIN_RETENTION = Duration.ofDays(1);
    /** Maximum session families pruned per database batch (one transaction). */
    public static final int PRUNE_BATCH_SIZE = 500;
    /**
     * Maximum batches of one pruning run: at most {@code PRUNE_BATCH_SIZE * PRUNE_MAX_BATCHES} families per run, far above
     * the sign-ins of the one owner between two runs; what is left waits for the next run.
     */
    public static final int PRUNE_MAX_BATCHES = 20;

    private static final int TOKEN_BYTES = 32;
    private static final int TOKEN_TEXT_LENGTH = 43;
    private static final int SHORT_ID_LENGTH = 8;
    /** The length of the salt of an installation for the credential digests: 128 bits. */
    static final int CREDENTIAL_SALT_BYTES = 16;
    /** Who revokes a family whose sign-in or credential is no longer the configured one: the server itself. */
    private static final String SIGN_IN_REVOKER = "system";
    /** The server itself as the actor of the audit row of such a revocation (the same name as the revoker of the family). */
    static final OwnerIdentity SERVER = OwnerIdentity.of(SIGN_IN_REVOKER);

    public record SessionPolicy(int ttlMinutes, @Nullable String updatedBy, @Nullable Instant updatedAt) {

        /** The {@link Shown} of the lifetime, for the form that changes it. */
        public String shown() {
            return Shown.of(ttlMinutes);
        }
    }

    /**
     * What one batch of the pruning deleted.
     *
     * @param deletedFamilies the session families the batch deleted
     * @param deletedTokens the tokens deleted with them
     */
    public record PrunedBatch(int deletedFamilies, int deletedTokens) {
    }

    /**
     * A sign-in and the credential it is bound to: the method ({@link AdminSignInMethod#PASSKEY},
     * {@link AdminSignInMethod#OIDC} or {@link AdminSignInMethod#TOKEN}) and the one-way
     * digest of the credential that the admin web checks for it (the admin token for a token sign-in, the issuer and the
     * owner's address for OpenID Connect), never the credential itself. A passkey sign-in has no digest: closing or resetting
     * a passkey revokes the passkey families instead.
     */
    public record SignInBinding(AdminSignInMethod method, @Nullable String credential) {

        public SignInBinding {
            Objects.requireNonNull(method, "method");
        }

        /** The binding of a passkey sign-in. */
        public static SignInBinding ofPasskey() {
            return new SignInBinding(AdminSignInMethod.PASSKEY, null);
        }

        /**
         * Whether a family that signed in with {@code familyMethod} and stored {@code familyCredential} may not be restored
         * under this, the configured sign-in: another method or, unless it is a passkey, a stored digest that differs from the
         * configured one (compared in constant time). A family without a digest (written before digests were stored) is always
         * refused for a token or OpenID Connect sign-in.
         */
        boolean refuses(AdminSignInMethod familyMethod, @Nullable String familyCredential) {
            if (method != familyMethod) {
                return true;
            }
            if (method == AdminSignInMethod.PASSKEY) {
                return false;
            }
            return credential == null || familyCredential == null
                    || !MessageDigest.isEqual(credential.getBytes(StandardCharsets.UTF_8),
                            familyCredential.getBytes(StandardCharsets.UTF_8));
        }
    }

    public record IssuedSession(String familyId, String rawToken, Instant expiresAt, long maxAgeSeconds) {
    }

    public record ActiveSessionView(String familyId, String shortId, AdminSignInMethod signInMethod,
            @Nullable String clientFamily, Instant createdAt, Instant lastSeenAt, Instant effectiveExpiresAt,
            boolean current) {
    }

    public record SessionsOverview(SessionPolicy policy, List<ActiveSessionView> activeSessions) {
    }

    public enum VerifyStatus {
        VALID,
        EXPIRED_OR_REVOKED,
        COMPROMISED
    }

    public record VerifyResult(VerifyStatus status, @Nullable Instant effectiveExpiresAt) {
    }

    public enum RestoreStatus {
        RESTORED,
        RESTORED_GRACE,
        REJECTED,
        COMPROMISED
    }

    public record RestoreResult(RestoreStatus status, @Nullable String familyId, @Nullable OwnerIdentity ownerIdentity,
            @Nullable String principalName, @Nullable AdminSignInMethod signInMethod, @Nullable String newRawToken,
            long maxAgeSeconds) {
    }

    private final AdminSessionRepository repository;
    private final OwnerAuditWriter audit;
    private final Clock clock;
    @Qualifier(LedgerIdConfiguration.RANDOM)
    private final SecureRandom random;

    @Transactional(readOnly = true)
    public SessionPolicy currentPolicy() {
        return toPolicy(repository.readPolicy());
    }

    /**
     * Sets the lifetime of the sessions, when it is still the one that the page showed ({@code shown}, see
     * {@link SessionPolicy#shown}).
     */
    public SessionPolicy updatePolicy(int value, @Nullable String unit, @Nullable String shown, OwnerIdentity actor) {
        int multiplier = unitMultiplier(unit);
        long totalMinutes = (long) value * multiplier;
        // the first write: the audit counter, before the policy row and the family rows (the order of the locks above);
        // a refusal below rolls the audit row back with the rest
        audit.record(actor, OwnerAction.SESSION_POLICY_SET, "admin-session", "ttlMinutes=" + totalMinutes);
        Instant now = clock.instant();
        SessionPolicy current = toPolicy(repository.readPolicy());
        Shown.require(shown, current.shown(), "admin-session-policy", "1");
        int inForce = current.ttlMinutes();
        if (!repository.updatePolicyIf(inForce, totalMinutes, actor.value(), now)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("admin-session-policy", "1"));
        }
        capLiveExpiries(Duration.ofMinutes(Math.min(inForce, totalMinutes)), now);
        return new SessionPolicy(Math.toIntExact(totalMinutes), actor.value(), now);
    }

    /**
     * Stores the end that a limit gives each live session family: its expiry becomes {@code created_at + limit} when that is
     * earlier. The limit is the lower of the policy that was in force and the new one, so a family that a lower limit has
     * ended keeps its end when the limit is raised later, and a raise never makes a family live longer than it was issued
     * for. A family created while a lowering commits may still carry the earlier limit; the policy in force caps it on every
     * check, and the next change of the policy stores that cap (the in-force limit is part of the lower one), so no change
     * brings it back. Two changes are serialized by the audit counter, so the later one reads the limit the earlier one
     * committed; the policy row is still set only while it holds the limit read here (a write of the row that committed in
     * between refuses this change with {@code CONCURRENT_MODIFICATION}), so the in-force limit is never stale. A restore or a
     * touch of a family that is lowered here waits for its row and then sees the lowered expiry.
     */
    private void capLiveExpiries(Duration limit, Instant now) {
        List<FamilyRow> ordered = repository.findLiveFamilies(now).stream()
                .sorted(Comparator.comparing(FamilyRow::familyId, AdminSessionRepository.FAMILY_LOCK_ORDER))
                .toList();
        for (FamilyRow family : ordered) {
            Instant cap = family.createdAt().plus(limit);
            if (cap.isBefore(family.expiresAt())) {
                repository.capExpiry(family.familyId(), cap);
            }
        }
    }

    /**
     * The salt of this installation for the digests of the credentials that session families are bound to (see
     * {@link SignInBinding}): {@value #CREDENTIAL_SALT_BYTES} random bytes as hex, made the first time it is asked for and
     * kept in the policy row from then on. It is not a secret; it makes the digests of one installation differ from those of
     * every other one.
     */
    public String credentialSalt() {
        Optional<String> stored = repository.readCredentialSalt();
        if (stored.isPresent()) {
            return stored.orElseThrow();
        }
        byte[] salt = new byte[CREDENTIAL_SALT_BYTES];
        random.nextBytes(salt);
        repository.setCredentialSaltIfAbsent(HexFormat.of().formatHex(salt));
        return repository.readCredentialSalt().orElseThrow();
    }

    /**
     * Opens a session family for a sign-in that just succeeded, bound to {@code signIn}: its method and the digest of the
     * credential it signed in with (see {@link #restoreAndRotate}).
     */
    public IssuedSession createSession(OwnerIdentity owner, String principalName, SignInBinding signIn,
            @Nullable String clientFamily) {
        Instant now = clock.instant();
        int ttlMinutes = repository.readPolicy().ttlMinutes();
        Duration ttl = Duration.ofMinutes(ttlMinutes);
        Instant expiresAt = now.plus(ttl);
        String familyId = UUID.randomUUID().toString();
        String rawToken = newRawToken();
        String normalizedClient = normalizeClientFamily(clientFamily);
        String credential = signIn.method() == AdminSignInMethod.PASSKEY ? null : signIn.credential();
        repository.insertFamily(new FamilyRow(familyId, owner.value(), principalName, signIn.method(), credential,
                normalizedClient, hashText(normalizedClient), now, now, expiresAt, null, null, null));
        repository.insertToken(new TokenRow(hashText(rawToken), familyId, now, null));
        return new IssuedSession(familyId, rawToken, expiresAt, ttl.getSeconds());
    }

    /**
     * Whether the session family has ended: it was revoked, or it is past its effective expiry (a policy that was just
     * lowered stored the earlier end of the families older than the new limit, which a later raise does not undo). Reads
     * only: nothing is touched or revoked. A blank id (a session without a family) and an unknown one have not ended here; the session filter refuses
     * an unknown family on the next request anyway.
     */
    public boolean hasEnded(@Nullable String familyId) {
        if (familyId == null || !VisibleText.hasVisibleGlyph(familyId)) {
            return false;
        }
        Instant now = clock.instant();
        PolicyRow policy = repository.readPolicy();
        return repository.findFamily(familyId)
                .map(family -> family.revokedAt() != null || !now.isBefore(effectiveExpiresAt(family, policy)))
                .orElse(false);
    }

    public VerifyResult verifyAndTouch(@Nullable String familyId, @Nullable String clientFamily) {
        if (familyId == null || !VisibleText.hasVisibleGlyph(familyId)) {
            return new VerifyResult(VerifyStatus.EXPIRED_OR_REVOKED, null);
        }
        Optional<FamilyRow> found = repository.findFamily(familyId);
        if (found.isEmpty()) {
            return new VerifyResult(VerifyStatus.EXPIRED_OR_REVOKED, null);
        }
        FamilyRow family = found.orElseThrow();
        Instant now = clock.instant();
        Instant effectiveExpires = effectiveExpiresAt(family, repository.readPolicy());
        if (family.revokedAt() != null || !now.isBefore(effectiveExpires)) {
            return new VerifyResult(VerifyStatus.EXPIRED_OR_REVOKED, effectiveExpires);
        }
        if (clientDiffers(family, clientFamily)) {
            revokeCompromised(family, AdminSessionRevocationReason.CLIENT_MISMATCH, now);
            return new VerifyResult(VerifyStatus.COMPROMISED, effectiveExpires);
        }
        if (!now.isBefore(family.lastSeenAt().plus(LAST_SEEN_TOUCH_INTERVAL))
                && !repository.touchFamily(familyId, now)) {
            return new VerifyResult(VerifyStatus.EXPIRED_OR_REVOKED, effectiveExpires);
        }
        return new VerifyResult(VerifyStatus.VALID, effectiveExpires);
    }

    /**
     * Restores a session from its persistent token and rotates the token. The family must still be live, signed in with the
     * sign-in that is configured now ({@code configured}) and, for a token or OpenID Connect sign-in, with the credential
     * that is configured now; a family that fails the last two is revoked ({@code SIGN_IN_CHANGED}) and refused.
     */
    public RestoreResult restoreAndRotate(@Nullable String rawToken, @Nullable String clientFamily,
            SignInBinding configured) {
        if (isMalformedToken(rawToken)) {
            return rejected();
        }
        String tokenHash = hashText(rawToken);
        Optional<TokenRow> foundToken = repository.findToken(tokenHash);
        if (foundToken.isEmpty()) {
            return rejected();
        }
        TokenRow token = foundToken.orElseThrow();
        Optional<FamilyRow> foundFamily = repository.findFamily(token.familyId());
        if (foundFamily.isEmpty()) {
            return rejected();
        }
        FamilyRow family = foundFamily.orElseThrow();
        Instant now = clock.instant();
        Instant effectiveExpires = effectiveExpiresAt(family, repository.readPolicy());
        if (family.revokedAt() != null || !now.isBefore(effectiveExpires)) {
            return rejected();
        }
        if (configured.refuses(family.signInMethod(), family.credentialBinding())) {
            // the audit number before the family row (the order of the locks above); a row only for a revocation
            audit.recordFirstIf(SERVER, OwnerAction.SIGN_IN_CHANGED, shortId(family.familyId()),
                    () -> repository.revokeFamily(family.familyId(), now, SIGN_IN_REVOKER,
                            AdminSessionRevocationReason.SIGN_IN_CHANGED),
                    "familyId=" + family.familyId());
            return rejected();
        }
        if (clientDiffers(family, clientFamily)) {
            revokeCompromised(family, AdminSessionRevocationReason.CLIENT_MISMATCH, now);
            return compromised();
        }
        if (token.rotatedAt() != null) {
            return handleAlreadyRotated(token, family, now, effectiveExpires);
        }
        // the token row first, without changing it: a restore whose token another one rotated meanwhile holds no family row,
        // so the revocation it may make takes the audit counter before the family row (the order of the locks above)
        if (!repository.lockUnrotatedToken(tokenHash)) {
            Optional<TokenRow> reloaded = repository.findToken(tokenHash);
            if (reloaded.isEmpty()) {
                return rejected();
            }
            return handleAlreadyRotated(reloaded.orElseThrow(), family, now, effectiveExpires);
        }
        // then the family row, before the token is rotated and the next one issued, so a revocation that commits first
        // refuses the restore (nothing is rotated) and one that comes later waits for it and ends the family it restored
        if (!repository.touchFamily(family.familyId(), now)) {
            return rejected();
        }
        // the token row is locked and was not rotated, so this rotation is the one
        repository.markTokenRotated(tokenHash, now);
        String nextToken = newRawToken();
        repository.insertToken(new TokenRow(hashText(nextToken), family.familyId(), now, null));
        long maxAgeSeconds = Math.max(1L, Duration.between(now, effectiveExpires).getSeconds());
        return new RestoreResult(RestoreStatus.RESTORED, family.familyId(), OwnerIdentity.of(family.ownerIdentity()),
                family.principalName(), family.signInMethod(), nextToken, maxAgeSeconds);
    }

    public void revokeOnLogout(@Nullable String familyId, @Nullable String rawToken) {
        Instant now = clock.instant();
        if (familyId != null && VisibleText.hasVisibleGlyph(familyId)) {
            repository.revokeFamily(familyId, now, "self", AdminSessionRevocationReason.LOGOUT);
            return;
        }
        if (isMalformedToken(rawToken)) {
            return;
        }
        repository.findToken(hashText(rawToken))
                .ifPresent(token -> repository.revokeFamily(token.familyId(), now, "self",
                        AdminSessionRevocationReason.LOGOUT));
    }

    public void revokeFamily(@Nullable String familyId, OwnerIdentity actor) {
        String trimmed = VisibleText.token(familyId);
        if (trimmed.isEmpty()) {
            throw ValidationException.invalid("familyId", ValidationReason.REQUIRED);
        }
        if (repository.findFamily(trimmed).filter(family -> family.revokedAt() == null).isEmpty()) {
            return;
        }
        // the first write: the audit counter, before the family row (the order of the locks above); a family that another
        // path revoked meanwhile refuses the change, which rolls the audit row back, so a row is left only for a revocation
        audit.record(actor, OwnerAction.SESSION_REVOKED, shortId(trimmed), "familyId=" + trimmed);
        if (!repository.revokeFamily(trimmed, clock.instant(), actor.value(), AdminSessionRevocationReason.REVOKED)) {
            throw new ConflictException(ConflictCode.CONCURRENT_MODIFICATION, List.of("admin-session-family", trimmed));
        }
    }

    public int revokeAll(OwnerIdentity actor) {
        // the audit number is the first write (the order of the locks above); the row counts what was revoked
        return audit.recordFirst(actor, OwnerAction.SESSION_REVOKED_ALL, "all",
                () -> repository.revokeAllLive(clock.instant(), actor.value(),
                        AdminSessionRevocationReason.REVOKED_ALL),
                count -> "revoked=" + count);
    }

    /**
     * Revokes, as {@code SIGN_IN_CHANGED}, every live session family that the configured sign-in ({@code configured}) does
     * not admit: one of another sign-in method, or bound to a credential that is no longer the configured one. The admin web
     * calls it when it starts, so a family that can never be restored again is not listed as active until somebody tries to
     * restore it. All of it is one transaction with one row of the owner's audit trail ({@code SIGN_IN_CHANGED}, actor
     * {@code system}, detail {@code revoked=<n>}), whose number is taken before any family row is locked (the order of the
     * locks above). When no live family needs it, nothing is written: a second start with the same settings revokes nothing
     * and writes no row. A family that has ended (by its expiry or by the policy) is left as it is.
     *
     * @return how many families it revoked
     */
    public int revokeFamiliesOfOtherSignIns(SignInBinding configured) {
        Objects.requireNonNull(configured, "configured");
        Instant now = clock.instant();
        if (notAdmitted(configured, now).isEmpty()) {
            return 0;
        }
        return audit.recordFirst(SERVER, OwnerAction.SIGN_IN_CHANGED, "admin-session", () -> {
            int revoked = 0;
            List<FamilyRow> ordered = notAdmitted(configured, now).stream()
                    .sorted(Comparator.comparing(FamilyRow::familyId, AdminSessionRepository.FAMILY_LOCK_ORDER))
                    .toList();
            for (FamilyRow family : ordered) {
                if (repository.revokeFamily(family.familyId(), now, SIGN_IN_REVOKER,
                        AdminSessionRevocationReason.SIGN_IN_CHANGED)) {
                    revoked++;
                }
            }
            return revoked;
        }, count -> "revoked=" + count);
    }

    /** The live families (not revoked, before their effective expiry) that {@code configured} does not admit. */
    private List<FamilyRow> notAdmitted(SignInBinding configured, Instant now) {
        PolicyRow policy = repository.readPolicy();
        return repository.findLiveFamilies(now).stream()
                .filter(family -> now.isBefore(effectiveExpiresAt(family, policy)))
                .filter(family -> configured.refuses(family.signInMethod(), family.credentialBinding()))
                .toList();
    }

    @Transactional(readOnly = true)
    public SessionsOverview overview(@Nullable String currentFamilyId) {
        PolicyRow policyRow = repository.readPolicy();
        Instant now = clock.instant();
        List<ActiveSessionView> active = repository.findLiveFamilies(now).stream()
                .map(row -> toActiveView(row, effectiveExpiresAt(row, policyRow), currentFamilyId))
                .filter(view -> now.isBefore(view.effectiveExpiresAt()))
                .toList();
        return new SessionsOverview(toPolicy(policyRow), active);
    }

    /**
     * One batch of the pruning of the session records, in one short transaction (the transaction of this method: its caller
     * {@link AdminSessionPruner} runs none of its own): deletes at most {@code batchSize} session families (and their tokens)
     * that were revoked, or that expired, before {@code cutoff}. A live family is never among them (its expiry is after now and it has no revocation), and nothing makes a family that
     * expired or was revoked before the cutoff live again, so the rows of a batch are only ever dead ones. A whole run is
     * {@link AdminSessionPruner}: it calls this once per batch, so each batch commits on its own, holds the locks of its
     * rows only until then, and a failure rolls back only its own batch.
     *
     * @param cutoff the instant before which an expiry or a revocation makes a family prunable ({@code now - retention})
     * @param batchSize the most families this transaction deletes (at least 1)
     */
    public PrunedBatch pruneBatch(@Nullable Instant cutoff, int batchSize) {
        if (cutoff == null) {
            throw new IllegalArgumentException("cutoff is required");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1");
        }
        AdminSessionRepository.PruneResult pruned = repository.pruneExpiredAndRevoked(cutoff, batchSize);
        return new PrunedBatch(pruned.deletedFamilies(), pruned.deletedTokens());
    }

    private RestoreResult handleAlreadyRotated(TokenRow token, FamilyRow family, Instant now, Instant effectiveExpires) {
        if (token.rotatedAt() != null && !now.isAfter(token.rotatedAt().plus(ROTATION_GRACE))) {
            if (!repository.touchFamily(family.familyId(), now)) {
                return rejected();
            }
            long maxAgeSeconds = Math.max(1L, Duration.between(now, effectiveExpires).getSeconds());
            return new RestoreResult(RestoreStatus.RESTORED_GRACE, family.familyId(),
                    OwnerIdentity.of(family.ownerIdentity()), family.principalName(), family.signInMethod(), null,
                    maxAgeSeconds);
        }
        revokeCompromised(family, AdminSessionRevocationReason.REUSE_DETECTED, now);
        return compromised();
    }

    /**
     * Revokes a compromised family and records it ({@code SESSION_COMPROMISE}): the audit number is taken before the family row
     * (the order of the locks above), and the row is written only when this call revoked the family.
     */
    private void revokeCompromised(FamilyRow family, AdminSessionRevocationReason reason, Instant now) {
        audit.recordFirstIf(OwnerIdentity.of(family.ownerIdentity()), OwnerAction.SESSION_COMPROMISE,
                shortId(family.familyId()),
                () -> repository.revokeFamily(family.familyId(), now, family.ownerIdentity(), reason),
                "reason=" + reason.name());
    }

    private static Instant effectiveExpiresAt(FamilyRow family, PolicyRow policy) {
        Instant policyCap = family.createdAt().plus(Duration.ofMinutes(policy.ttlMinutes()));
        return family.expiresAt().isBefore(policyCap) ? family.expiresAt() : policyCap;
    }

    private static ActiveSessionView toActiveView(FamilyRow row, Instant effectiveExpires,
            @Nullable String currentFamilyId) {
        return new ActiveSessionView(row.familyId(), shortId(row.familyId()), row.signInMethod(), row.clientFamily(),
                row.createdAt(), row.lastSeenAt(), effectiveExpires, Objects.equals(row.familyId(), currentFamilyId));
    }

    private static SessionPolicy toPolicy(PolicyRow row) {
        return new SessionPolicy(row.ttlMinutes(), row.updatedBy(), row.updatedAt());
    }

    private static boolean clientDiffers(FamilyRow family, @Nullable String clientFamily) {
        byte[] expected = HexFormat.of().parseHex(Objects.requireNonNull(family.clientHash(), "clientHash"));
        byte[] presented = HexFormat.of().parseHex(hashText(normalizeClientFamily(clientFamily)));
        return !MessageDigest.isEqual(expected, presented);
    }

    private static int unitMultiplier(@Nullable String unit) {
        return AdminSessionTtlUnit.fromWireValue(unit)
                .orElseThrow(() -> ValidationException.invalid("ttlUnit", ValidationReason.UNKNOWN_VALUE,
                        AdminSessionTtlUnit.wireValues(), String.valueOf(unit)))
                .minutes();
    }

    private static String normalizeClientFamily(@Nullable String clientFamily) {
        return VisibleText.hasVisibleGlyph(clientFamily) ? VisibleText.stripEdges(clientFamily) : "Other / Other";
    }

    private static String shortId(String familyId) {
        return familyId.length() <= SHORT_ID_LENGTH ? familyId : familyId.substring(0, SHORT_ID_LENGTH);
    }

    private static RestoreResult rejected() {
        return new RestoreResult(RestoreStatus.REJECTED, null, null, null, null, null, 0L);
    }

    private static RestoreResult compromised() {
        return new RestoreResult(RestoreStatus.COMPROMISED, null, null, null, null, null, 0L);
    }

    private String newRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hashText(String text) {
        return Sha256.ofText(text).hex();
    }

    static boolean isMalformedToken(@Nullable String token) {
        if (token == null || token.length() != TOKEN_TEXT_LENGTH) {
            return true;
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!ok) {
                return true;
            }
        }
        return false;
    }
}
