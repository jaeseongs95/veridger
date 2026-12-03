// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdminSessionRepository.FamilyRow;
import org.veridger.database.repository.AdminSessionRepository.PolicyRow;
import org.veridger.database.repository.AdminSessionRepository.TokenRow;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.domain.value.Sha256;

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

    @Test
    @DisplayName("admin session policy reads default 1440 minutes and updates atomically")
    void policyReadsAndUpdates() {
        PolicyRow initial = repo.readPolicy();
        assertThat(initial.ttlMinutes()).isEqualTo(1440);

        try {
            ctx.tx(() -> {
                repo.updatePolicy(720, "passkey:owner", START);
                return null;
            });
            PolicyRow updated = repo.readPolicy();
            assertThat(updated.ttlMinutes()).isEqualTo(720);
            assertThat(updated.updatedBy()).isEqualTo("passkey:owner");
            assertThat(updated.updatedAt()).isEqualTo(START);
        } finally {
            ctx.tx(() -> {
                repo.updatePolicy(1440, null, null);
                return null;
            });
        }
    }

    @Test
    @DisplayName("admin session family and token rotation enforce single winner, touch, and method/all revocation")
    void familyTokenLifecycleAndRevocations() {
        String fam1 = UUID.randomUUID().toString();
        String fam2 = UUID.randomUUID().toString();
        String clientHash = Sha256.ofText("Chrome / Windows").hex();
        String tokHash1 = Sha256.ofText("raw-token-1-" + fam1).hex();
        String tokHash2 = Sha256.ofText("raw-token-2-" + fam2).hex();

        ctx.tx(() -> {
            repo.insertFamily(new FamilyRow(fam1, "passkey:owner", "owner", "PASSKEY", "Chrome / Windows",
                    clientHash, START, START, START.plusSeconds(86400), null, null, null));
            repo.insertToken(new TokenRow(tokHash1, fam1, START, null));
            repo.insertFamily(new FamilyRow(fam2, "oidc:https://idp#sub", "owner", "OIDC", "Firefox / Linux",
                    Sha256.ofText("Firefox / Linux").hex(), START, START.plusSeconds(10),
                    START.plusSeconds(86400), null, null, null));
            repo.insertToken(new TokenRow(tokHash2, fam2, START, null));
            return null;
        });

        assertThat(ctx.tx(() -> repo.markTokenRotated(tokHash1, START.plusSeconds(5)))).isTrue();
        assertThat(ctx.tx(() -> repo.markTokenRotated(tokHash1, START.plusSeconds(6)))).isFalse();
        assertThat(repo.findToken(tokHash1).orElseThrow().rotatedAt()).isEqualTo(START.plusSeconds(5));

        assertThat(ctx.tx(() -> repo.touchFamily(fam1, START.plusSeconds(120)))).isTrue();
        assertThat(repo.findFamily(fam1).orElseThrow().lastSeenAt()).isEqualTo(START.plusSeconds(120));
        assertThat(ctx.tx(() -> repo.touchFamily(fam1, START.plusSeconds(86400)))).isFalse();
        assertThat(repo.findFamily(fam1).orElseThrow().lastSeenAt()).isEqualTo(START.plusSeconds(120));
        assertThat(repo.findLiveFamilies(START.plusSeconds(121))).extracting(FamilyRow::familyId)
                .containsSubsequence(fam1, fam2);

        assertThat(ctx.tx(() -> repo.revokeLiveByMethod("PASSKEY", START.plusSeconds(200), "passkey:owner",
                "PASSKEY_CHANGED"))).isEqualTo(1);
        assertThat(ctx.tx(() -> repo.touchFamily(fam1, START.plusSeconds(205)))).isFalse();
        assertThat(repo.findFamily(fam1).orElseThrow().revocationReason()).isEqualTo("PASSKEY_CHANGED");
        assertThat(ctx.tx(() -> repo.revokeFamily(fam1, START.plusSeconds(205), "passkey:owner", "REVOKED")))
                .isFalse();

        assertThat(ctx.tx(() -> repo.revokeAllLive(START.plusSeconds(210), "passkey:owner", "REVOKED_ALL")))
                .isEqualTo(1);
        assertThat(repo.findLiveFamilies(START.plusSeconds(210))).isEmpty();
    }
}
