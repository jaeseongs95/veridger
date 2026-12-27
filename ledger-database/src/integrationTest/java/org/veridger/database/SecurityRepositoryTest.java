// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.PasskeyRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.Issue;
import org.veridger.domain.model.OwnerPasskey;
import org.veridger.domain.model.Project;

/**
 * Regression tests for v4.3.1 database security fixes:
 * AW-01 (monotonic signatureCount in V13 owner_passkey_counter), APP-02 (exact-case verification in PasskeyRepository;
 * the one of GrantStateRepository is in {@code GrantStateTest}), and APP-03 (chunked IN queries above 500 IDs in
 * EntityLookupRepository).
 */
@VeridgerKind("INT")
@DatabaseTest
class SecurityRepositoryTest {

    private LedgerTestContext ctx;
    private Seed seed;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        seed = new Seed(ctx);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9483")
    @Test
    @DisplayName("SEC-AW-01: PasskeyRepository advances signatureCount monotonically, refuses a replay that waited for the login it copies, and (APP-02) enforces exact-case credential lookup")
    void aw01_andApp02_passkeyCounterAndExactCase() throws Exception {
        PasskeyRepository repo = ctx.bean(PasskeyRepository.class);
        String id = "CredMixedCase-" + UUID.randomUUID().toString().replace("-", "");
        Instant t0 = LedgerTestContext.START;
        OwnerPasskey passkey = new OwnerPasskey(id, "UserHandleCase", "cHVibGljLWtleQ", 2L, 1, 0, 0, "usb",
                "YXR0ZXN0", "yubikey", "AABB-CCDD-EEFF-0011", "cli:owner", t0);
        ctx.txVoid(() -> repo.insert(passkey));

        assertThat(repo.exists(id)).isTrue();
        assertThat(repo.exists(id.toLowerCase(Locale.ROOT))).isFalse();
        assertThat(repo.findLive(id.toLowerCase(Locale.ROOT))).isEmpty();
        assertThat(repo.findLive(id)).get().extracting(OwnerPasskey::signatureCount).isEqualTo(2L);

        // Advance monotonically to 7
        assertThat(ctx.tx(() -> repo.advanceSignatureCount(id, 7L, t0.plusSeconds(10)))).isTrue();
        assertThat(repo.findLive(id)).get().extracting(OwnerPasskey::signatureCount).isEqualTo(7L);

        // Rollback attempt to 4 and equal non-zero counter 7 must both return false and not regress stored 7
        assertThat(ctx.tx(() -> repo.advanceSignatureCount(id, 4L, t0.plusSeconds(20)))).isFalse();
        assertThat(ctx.tx(() -> repo.advanceSignatureCount(id, 7L, t0.plusSeconds(25)))).isFalse();
        assertThat(repo.findLive(id)).get().extracting(OwnerPasskey::signatureCount).isEqualTo(7L);

        // owner_passkey itself remains append-only (original column untouched)
        long baseCount = ctx.jdbc()
                .sql("SELECT signature_count FROM owner_passkey WHERE credential_id = :id")
                .param("id", id).query(Long.class).single();
        assertThat(baseCount).isEqualTo(2L);

        // The counter 8 is replayed while the login that brings it is not committed yet: the replay still read 7
        Future<Boolean> replay = ctx.tx(() -> {
            assertThat(repo.advanceSignatureCount(id, 8L, t0.plusSeconds(30))).isTrue();
            return Parallel.startBehind(ctx.jdbc(),
                    () -> ctx.tx(() -> repo.advanceSignatureCount(id, 8L, t0.plusSeconds(30))));
        });
        assertThat(replay.get(60, TimeUnit.SECONDS)).isFalse();
        assertThat(repo.findLive(id)).get().extracting(OwnerPasskey::signatureCount).isEqualTo(8L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10300")
    @Test
    @DisplayName("a login without a counter that waits for a login that starts to count is refused, and two logins without a counter "
            + "at the same time both pass")
    void aLoginWithoutACounterIsJudgedAfterTheOneItWaitsFor() throws Exception {
        PasskeyRepository repo = ctx.bean(PasskeyRepository.class);
        String id = "Counterless-" + UUID.randomUUID().toString().replace("-", "");
        Instant t0 = LedgerTestContext.START;
        ctx.txVoid(() -> repo.insert(new OwnerPasskey(id, "UserHandle", "cHVibGljLWtleQ", 0L, 1, 0, 0, "internal",
                "YXR0ZXN0", "phone", "AABB-CCDD-EEFF-0011", "cli:owner", t0)));

        Future<Boolean> alike = ctx.tx(() -> {
            assertThat(repo.advanceSignatureCount(id, 0L, t0.plusSeconds(10))).isTrue();
            return Parallel.startBehind(ctx.jdbc(),
                    () -> ctx.tx(() -> repo.advanceSignatureCount(id, 0L, t0.plusSeconds(10))));
        });
        assertThat(alike.get(60, TimeUnit.SECONDS)).isTrue();

        Future<Boolean> behind = ctx.tx(() -> {
            assertThat(repo.advanceSignatureCount(id, 1L, t0.plusSeconds(20))).isTrue();
            return Parallel.startBehind(ctx.jdbc(),
                    () -> ctx.tx(() -> repo.advanceSignatureCount(id, 0L, t0.plusSeconds(20))));
        });
        assertThat(behind.get(60, TimeUnit.SECONDS)).isFalse();
        assertThat(repo.findLive(id)).get().extracting(OwnerPasskey::signatureCount).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9485")
    @Test
    @DisplayName("SEC-APP-03: EntityLookupRepository finds an issue among more than 500 IDs")
    void app03_largeInClausesAreChunked() {
        Project project = seed.project();
        Issue issue = seed.issue(project, 1, "chunk target", LedgerTestContext.START);
        List<String> ids = new ArrayList<>(IntStream.range(0, 650)
                .mapToObj(i -> "MISSING-I-" + String.format("%04d", i + 1000))
                .toList());
        ids.add(issue.id().value());

        EntityLookupRepository lookup = ctx.bean(EntityLookupRepository.class);
        assertThat(lookup.issues(ids)).extracting(EntityLookupRepository.Found::id)
                .containsExactly(issue.id().value());
    }
}
