// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdminSessionRepository.FamilyRow;
import org.veridger.database.repository.AdminSessionRepository.PolicyRow;
import org.veridger.database.repository.AdminSessionRepository.PruneResult;
import org.veridger.database.repository.AdminSessionRepository.TokenRow;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.Sha256;
import org.veridger.testplatform.database.StoredRows;

@VeridgerKind("INT")
@DatabaseTest
class AdminSessionRepositoryTest {

    private static final Instant START = Instant.parse("2026-12-02T00:00:00Z");

    private LedgerTestContext ctx;
    private AdminSessionRepository repo;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        repo = ctx.bean(AdminSessionRepository.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0444")
    @ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("admin session policy reads default 1440 minutes and updates atomically")
    void policyReadsAndUpdates() {
        PolicyRow initial = repo.readPolicy();
        assertThat(initial.ttlMinutes()).isEqualTo(1440);

        try {
            ctx.txVoid(() -> repo.updatePolicy(720, "passkey:owner", START));
            PolicyRow updated = repo.readPolicy();
            assertThat(updated.ttlMinutes()).isEqualTo(720);
            assertThat(updated.updatedBy()).isEqualTo("passkey:owner");
            assertThat(updated.updatedAt()).isEqualTo(START);
        } finally {
            ctx.txVoid(() -> repo.updatePolicy(1440, null, null));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0445")
    @ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("capExpiry lowers the stored expiry of a family to an earlier instant and never moves it later; updatePolicyIf sets the policy only while it holds the expected lifetime")
    void capExpiryOnlyLowers() {
        String family = UUID.randomUUID().toString();
        ctx.txVoid(() -> repo.insertFamily(new FamilyRow(family, "passkey:owner", "owner", AdminSignInMethod.PASSKEY, null,
                "Chrome / Windows",
                Sha256.ofText("Chrome / Windows").hex(), START, START, START.plusSeconds(86400), null, null, null)));
        PolicyRow before = repo.readPolicy();

        assertThat(ctx.tx(() -> repo.capExpiry(family, START.plusSeconds(900)))).isTrue();
        assertThat(repo.findFamily(family).orElseThrow().expiresAt()).isEqualTo(START.plusSeconds(900));
        assertThat(ctx.tx(() -> repo.capExpiry(family, START.plusSeconds(86400)))).isFalse();
        assertThat(ctx.tx(() -> repo.capExpiry(family, START.plusSeconds(900)))).isFalse();
        assertThat(repo.findFamily(family).orElseThrow().expiresAt()).isEqualTo(START.plusSeconds(900));
        assertThat(ctx.tx(() -> repo.capExpiry(UUID.randomUUID().toString(), START))).isFalse();

        try {
            assertThat(ctx.tx(() -> repo.updatePolicyIf(before.ttlMinutes() + 1, 60, "passkey:owner", START))).isFalse();
            assertThat(repo.readPolicy()).isEqualTo(before);
            assertThat(ctx.tx(() -> repo.updatePolicyIf(before.ttlMinutes(), 60, "passkey:owner", START))).isTrue();
            assertThat(repo.readPolicy().ttlMinutes()).isEqualTo(60);
        } finally {
            ctx.txVoid(() -> repo.updatePolicy(before.ttlMinutes(), before.updatedBy(), before.updatedAt()));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0441")
    @ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("ASB-KDF-03: the salt of the installation is empty until it is set, is set only while it is empty, and is then kept; a full token digest fits the binding of a family")
    void credentialSaltIsSetOnce() {
        JdbcClient jdbc = ctx.jdbc();
        String before = repo.readCredentialSalt().orElse(null);
        try {
            ctx.tx(() -> jdbc.sql("UPDATE admin_session_policy SET credential_salt = NULL WHERE id = 1").update());
            assertThat(repo.readCredentialSalt()).isEmpty();
            assertThat(ctx.tx(() -> repo.setCredentialSaltIfAbsent("aa".repeat(16)))).isTrue();
            assertThat(repo.readCredentialSalt()).contains("aa".repeat(16));
            assertThat(ctx.tx(() -> repo.setCredentialSaltIfAbsent("bb".repeat(16)))).as("a set salt is kept").isFalse();
            assertThat(repo.readCredentialSalt()).contains("aa".repeat(16));
        } finally {
            ctx.tx(() -> jdbc.sql("UPDATE admin_session_policy SET credential_salt = :salt WHERE id = 1")
                    .param("salt", before).update());
        }
        String family = UUID.randomUUID().toString();
        String digest = "pbkdf2-sha256$600000$" + "aa".repeat(16) + "$" + "cd".repeat(32);
        ctx.txVoid(() -> repo.insertFamily(new FamilyRow(family, "token:owner", "owner", AdminSignInMethod.TOKEN, digest,
                "Chrome / Windows",
                Sha256.ofText("Chrome / Windows").hex(), START, START, START.plusSeconds(86400), START, "self",
                AdminSessionRevocationReason.LOGOUT)));
        assertThat(repo.findFamily(family).orElseThrow().credentialBinding()).isEqualTo(digest);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0442")
    @ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("admin session family and token rotation enforce single winner, touch, and method/all revocation")
    void familyTokenLifecycleAndRevocations() {
        // revocations by method and the list of live families span every session: a database of its own
        try (LedgerTestContext own = LedgerTestContext.create()) {
            setUp(own);
            String fam1 = UUID.randomUUID().toString();
            String fam2 = UUID.randomUUID().toString();
            String clientHash = Sha256.ofText("Chrome / Windows").hex();
            String tokHash1 = Sha256.ofText("raw-token-1-" + fam1).hex();
            String tokHash2 = Sha256.ofText("raw-token-2-" + fam2).hex();

            ctx.txVoid(() -> {
                repo.insertFamily(new FamilyRow(fam1, "passkey:owner", "owner", AdminSignInMethod.PASSKEY, null,
                        "Chrome / Windows",
                        clientHash, START, START, START.plusSeconds(86400), null, null, null));
                repo.insertToken(new TokenRow(tokHash1, fam1, START, null));
                repo.insertFamily(new FamilyRow(fam2, "oidc:https://idp#sub", "owner", AdminSignInMethod.OIDC,
                        "ab".repeat(32), "Firefox / Linux",
                        Sha256.ofText("Firefox / Linux").hex(), START, START.plusSeconds(10),
                        START.plusSeconds(86400), null, null, null));
                repo.insertToken(new TokenRow(tokHash2, fam2, START, null));
            });

            assertThat(repo.findFamily(fam2).orElseThrow().credentialBinding()).isEqualTo("ab".repeat(32));
            assertThat(repo.findFamily(fam1).orElseThrow().credentialBinding()).isNull();
            assertThat(ctx.tx(() -> repo.markTokenRotated(tokHash1, START.plusSeconds(5)))).isTrue();
            assertThat(ctx.tx(() -> repo.markTokenRotated(tokHash1, START.plusSeconds(6)))).isFalse();
            assertThat(repo.findToken(tokHash1).orElseThrow().rotatedAt()).isEqualTo(START.plusSeconds(5));

            assertThat(ctx.tx(() -> repo.touchFamily(fam1, START.plusSeconds(120)))).isTrue();
            assertThat(repo.findFamily(fam1).orElseThrow().lastSeenAt()).isEqualTo(START.plusSeconds(120));
            assertThat(ctx.tx(() -> repo.touchFamily(fam1, START.plusSeconds(86400)))).isFalse();
            assertThat(repo.findFamily(fam1).orElseThrow().lastSeenAt()).isEqualTo(START.plusSeconds(120));
            assertThat(repo.findLiveFamilies(START.plusSeconds(121))).extracting(FamilyRow::familyId)
                    .containsSubsequence(fam1, fam2);

            assertThat(ctx.tx(() -> repo.revokeLiveByMethod(AdminSignInMethod.PASSKEY, START.plusSeconds(200),
                    "passkey:owner", AdminSessionRevocationReason.PASSKEY_CHANGED))).isEqualTo(1);
            assertThat(ctx.tx(() -> repo.touchFamily(fam1, START.plusSeconds(205)))).isFalse();
            assertThat(repo.findFamily(fam1).orElseThrow().revocationReason())
                    .isEqualTo(AdminSessionRevocationReason.PASSKEY_CHANGED);
            assertThat(ctx.tx(() -> repo.revokeFamily(fam1, START.plusSeconds(205), "passkey:owner",
                    AdminSessionRevocationReason.REVOKED))).isFalse();

            assertThat(ctx.tx(() -> repo.revokeAllLive(START.plusSeconds(210), "passkey:owner",
                    AdminSessionRevocationReason.REVOKED_ALL))).isEqualTo(1);
            assertThat(repo.findLiveFamilies(START.plusSeconds(210))).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0446")
    @Test
    @DisplayName("LKO-08 the lock of an unrotated token answers true and leaves it unrotated; after its rotation and for an unknown token the lock answers false")
    void lockUnrotatedTokenOnlyLocksAnUnrotatedToken() {
        String family = UUID.randomUUID().toString();
        String token = Sha256.ofText("raw-token-lock-" + family).hex();
        ctx.txVoid(() -> {
            repo.insertFamily(new FamilyRow(family, "passkey:owner", "owner", AdminSignInMethod.PASSKEY, null,
                    "Chrome / Windows",
                    Sha256.ofText("Chrome / Windows").hex(), START, START, START.plusSeconds(86400), null, null, null));
            repo.insertToken(new TokenRow(token, family, START, null));
        });

        assertThat(ctx.tx(() -> repo.lockUnrotatedToken(token))).isTrue();
        assertThat(repo.findToken(token).orElseThrow().rotatedAt()).isNull();
        assertThat(ctx.tx(() -> repo.lockUnrotatedToken(Sha256.ofText("unknown-" + family).hex()))).isFalse();
        assertThat(ctx.tx(() -> repo.markTokenRotated(token, START.plusSeconds(5)))).isTrue();
        assertThat(ctx.tx(() -> repo.lockUnrotatedToken(token))).isFalse();
        assertThat(repo.findToken(token).orElseThrow().rotatedAt()).isEqualTo(START.plusSeconds(5));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0443")
    @ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("pruneExpiredAndRevoked deletes only families past cutoff and preserves active or within-retention rows")
    void pruneRespectsRetentionCutoffAndBatchLimit() {
        Instant pruneStart = Instant.parse("2020-01-01T00:00:00Z");
        Instant cutoff = pruneStart.plus(java.time.Duration.ofDays(30));
        String oldExpired = UUID.randomUUID().toString();
        String oldRevoked = UUID.randomUUID().toString();
        String oldExpiredRecentRevoke = UUID.randomUUID().toString();
        String exactCutoff = UUID.randomUUID().toString();
        String liveWithOldToken = UUID.randomUUID().toString();

        ctx.txVoid(() -> {
            // Eligible: expired 1 second before cutoff
            repo.insertFamily(new FamilyRow(oldExpired, "passkey:owner", "owner", AdminSignInMethod.PASSKEY, null,
                    "Chrome / Windows",
                    Sha256.ofText("Chrome / Windows").hex(), pruneStart, pruneStart, cutoff.minusSeconds(1), null,
                    null, null));
            repo.insertToken(new TokenRow(Sha256.ofText("t-exp-1-" + oldExpired).hex(), oldExpired, pruneStart,
                    pruneStart.plusSeconds(5)));
            repo.insertToken(new TokenRow(Sha256.ofText("t-exp-2-" + oldExpired).hex(), oldExpired,
                    pruneStart.plusSeconds(5), null));

            // Eligible: revoked 1 second before cutoff
            repo.insertFamily(new FamilyRow(oldRevoked, "passkey:owner", "owner", AdminSignInMethod.PASSKEY, null,
                    "Chrome / Windows",
                    Sha256.ofText("Chrome / Windows").hex(), pruneStart, pruneStart, cutoff.plusSeconds(100),
                    cutoff.minusSeconds(1), "passkey:owner", AdminSessionRevocationReason.REVOKED));
            repo.insertToken(
                    new TokenRow(Sha256.ofText("t-rev-" + oldRevoked).hex(), oldRevoked, pruneStart, null));

            // Preserved: expired before cutoff, but revoked within retention (keeps recent reuse-detection history)
            repo.insertFamily(new FamilyRow(oldExpiredRecentRevoke, "passkey:owner", "owner",
                    AdminSignInMethod.PASSKEY, null,
                    "Chrome / Windows", Sha256.ofText("Chrome / Windows").hex(), pruneStart, pruneStart,
                    cutoff.minusSeconds(100), cutoff.plusSeconds(1), "passkey:owner",
                    AdminSessionRevocationReason.REUSE_DETECTED));
            repo.insertToken(new TokenRow(Sha256.ofText("t-rrev-" + oldExpiredRecentRevoke).hex(),
                    oldExpiredRecentRevoke, pruneStart, null));

            // Preserved: expiresAt equals cutoff exactly (requires strictly < cutoff)
            repo.insertFamily(new FamilyRow(exactCutoff, "passkey:owner", "owner", AdminSignInMethod.PASSKEY, null,
                    "Chrome / Windows",
                    Sha256.ofText("Chrome / Windows").hex(), pruneStart, pruneStart, cutoff, null, null, null));
            repo.insertToken(new TokenRow(Sha256.ofText("t-cut-" + exactCutoff).hex(), exactCutoff, pruneStart, null));

            // Preserved: live family created early with an old rotated token
            repo.insertFamily(new FamilyRow(liveWithOldToken, "passkey:owner", "owner", AdminSignInMethod.PASSKEY, null,
                    "Chrome / Windows", Sha256.ofText("Chrome / Windows").hex(), pruneStart.minusSeconds(1000), pruneStart,
                    cutoff.plusSeconds(86400), null, null, null));
            repo.insertToken(new TokenRow(Sha256.ofText("t-live-old-" + liveWithOldToken).hex(), liveWithOldToken,
                    pruneStart.minusSeconds(1000), pruneStart.minusSeconds(500)));
            repo.insertToken(new TokenRow(Sha256.ofText("t-live-cur-" + liveWithOldToken).hex(), liveWithOldToken,
                    pruneStart.minusSeconds(500), null));
        });

        assertThat(ctx.tx(() -> repo.pruneExpiredAndRevoked(cutoff, 0))).isEqualTo(new PruneResult(0, 0));

        // Batch size 1 deletes one eligible family and its tokens, leaving the second eligible family for next batch
        PruneResult first = ctx.tx(() -> repo.pruneExpiredAndRevoked(cutoff, 1));
        assertThat(first.deletedFamilies()).isEqualTo(1);
        assertThat(first.deletedTokens()).isBetween(1, 2);

        PruneResult second = ctx.tx(() -> repo.pruneExpiredAndRevoked(cutoff, 10));
        assertThat(second.deletedFamilies()).isEqualTo(1);
        assertThat(first.deletedTokens() + second.deletedTokens()).isEqualTo(3);

        PruneResult empty = ctx.tx(() -> repo.pruneExpiredAndRevoked(cutoff, 10));
        assertThat(empty).isEqualTo(new PruneResult(0, 0));

        assertThat(repo.findFamily(oldExpired)).isEmpty();
        assertThat(repo.findFamily(oldRevoked)).isEmpty();
        assertThat(repo.findFamily(oldExpiredRecentRevoke)).isPresent();
        assertThat(repo.findFamily(exactCutoff)).isPresent();
        assertThat(repo.findFamily(liveWithOldToken)).isPresent();
        assertThat(repo.findToken(Sha256.ofText("t-live-old-" + liveWithOldToken).hex())).isPresent();
        assertThat(repo.findToken(Sha256.ofText("t-live-cur-" + liveWithOldToken).hex())).isPresent();
    }
}
