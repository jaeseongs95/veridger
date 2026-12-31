// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.AdminSessionPruner;
import org.veridger.application.admin.AdminSessionService;
import org.veridger.application.admin.AdminSessionService.IssuedSession;
import org.veridger.application.admin.AdminSessionService.SignInBinding;
import org.veridger.application.admin.AdminSessionService.VerifyStatus;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.AdminSessionRepository;
import org.veridger.database.repository.AdminSessionRepository.FamilyRow;
import org.veridger.database.repository.AdminSessionRepository.TokenRow;
import org.veridger.domain.rule.AdminSessionRevocationReason;
import org.veridger.domain.rule.AdminSignInMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.database.LockWaits;
import org.veridger.testplatform.database.StoredRows;

/**
 * The pruning of the admin session records in batches that commit one by one, on PostgreSQL: a run deletes every
 * prunable family in several bounded transactions, each batch is committed before the next one starts (its locks end there),
 * a failure of a later batch keeps the earlier ones, a run stops at its batch limit, and live or recent sessions are kept.
 *
 * <p>Every test starts from an empty set of session records, so that the batches hold exactly the rows the test made (the
 * tables are global and the clock of the context is shared; no other test of this context relies on session rows that an
 * earlier test left).
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.ADMIN_SESSIONS, mode = ResourceAccessMode.READ_WRITE)
class AdminSessionPruneTest {

    private static final SignInBinding PASSKEY = SignInBinding.ofPasskey();
    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String CLIENT = "Chrome / Windows";
    private static final Duration RETENTION = AdminSessionService.DEFAULT_RETENTION;

    @BeforeEach
    void noSessionRecords(LedgerAppContext ctx) {
        JdbcClient jdbc = ctx.jdbc();
        // every token belongs to a family, so no token is left after the first statement and no family after the second
        jdbc.sql("DELETE FROM admin_session_token WHERE family_id IN (SELECT family_id FROM admin_session_family)").update();
        jdbc.sql("DELETE FROM admin_session_family WHERE family_id NOT IN (SELECT family_id FROM admin_session_token)")
                .update();
        AdminSessionService sessions = ctx.bean(AdminSessionService.class);
        sessions.updatePolicy(AdminSessionService.DEFAULT_TTL_MINUTES, "minutes", sessions.currentPolicy().shown(), OWNER);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7968")
    @Test
    @DisplayName("with more prunable families than one batch holds (7 families with 2 tokens each, batches of 3) one run deletes all of them in 3 batches (3 + 3 + 1) and is not capped; the live session, a family revoked inside the retention and a family expired inside it are kept, and the live one still verifies")
    void aRunDeletesEveryPrunableFamilyInSeveralBatchesAndKeepsTheRest(LedgerAppContext ctx) {
        AdminSessionPruner pruner = ctx.bean(AdminSessionPruner.class);
        AdminSessionService service = ctx.bean(AdminSessionService.class);
        Instant now = ctx.bean(TestClock.class).instant();
        List<String> stale = stale(ctx, now, 7);
        String revokedRecently = family(ctx, "recent-revoked", now.minus(Duration.ofDays(40)),
                now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(29)), 1);
        String expiredRecently = family(ctx, "recent-expired", now.minus(Duration.ofDays(31)),
                now.minus(Duration.ofDays(29)), null, 1);
        IssuedSession live = service.createSession(OWNER, "owner", PASSKEY, CLIENT);

        AdminSessionPruner.Run run = pruner.prune(RETENTION, 3, 10);

        assertThat(run).isEqualTo(new AdminSessionPruner.Run(7, 14, 3, false));
        assertThat(present(ctx, stale)).isZero();
        assertThat(tokensOf(ctx, stale)).isZero();
        assertThat(present(ctx, List.of(revokedRecently, expiredRecently, live.familyId()))).isEqualTo(3);
        assertThat(tokensOf(ctx, List.of(revokedRecently, expiredRecently, live.familyId()))).isEqualTo(3);
        assertThat(service.verifyAndTouch(live.familyId(), CLIENT).status()).isEqualTo(VerifyStatus.VALID);
        assertThat(pruner.prune(RETENTION, 3, 10)).isEqualTo(new AdminSessionPruner.Run(0, 0, 1, false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7969")
    @Test
    @DisplayName("each batch commits before the next one starts: while the third batch (batches of 2 over 5 families) waits for a row that another transaction holds, the first four families are already gone for every other connection and only the fifth is left; the run then ends with all 5 deleted in 3 batches")
    void eachBatchCommitsBeforeTheNextOneStarts(LedgerAppContext ctx)
            throws InterruptedException, ExecutionException, TimeoutException {
        AdminSessionPruner pruner = ctx.bean(AdminSessionPruner.class);
        Instant now = ctx.bean(TestClock.class).instant();
        List<String> stale = stale(ctx, now, 5);
        String last = stale.getLast();
        HeldTransaction<Integer> holder = HeldTransaction.start(ctx, () -> ctx.jdbc()
                .sql("UPDATE admin_session_family SET principal_name = 'held' WHERE family_id = :id")
                .param("id", last).update());
        int holderPid = holder.awaitHeld();

        Future<AdminSessionPruner.Run> run = Parallel.start(() -> pruner.prune(RETENTION, 2, 10));
        LockWaits.awaitWaitingFor(ctx.jdbc(), holderPid);

        assertThat(present(ctx, stale.subList(0, 4)))
                .as("the batches before the waiting one are committed and their row locks released").isZero();
        assertThat(present(ctx, List.of(last))).isEqualTo(1);
        assertThat(holder.release()).isEqualTo(1);
        assertThat(run.get(30, TimeUnit.SECONDS)).isEqualTo(new AdminSessionPruner.Run(5, 10, 3, false));
        assertThat(present(ctx, stale)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7970")
    @Test
    @DisplayName("a failure of the second batch (a token row that another transaction adds to one of its families makes its delete fail) rolls back only that batch: the run fails, the two families of the first batch stay deleted, the two of the second batch and their tokens stay; the next run deletes them")
    void aFailedBatchKeepsTheBatchesBeforeIt(LedgerAppContext ctx) throws InterruptedException, ExecutionException,
            TimeoutException {
        AdminSessionPruner pruner = ctx.bean(AdminSessionPruner.class);
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        Instant now = ctx.bean(TestClock.class).instant();
        List<String> stale = stale(ctx, now, 4);
        List<String> firstBatch = stale.subList(0, 2);
        List<String> secondBatch = stale.subList(2, 4);
        HeldTransaction<Boolean> holder = HeldTransaction.start(ctx, () -> {
            repository.insertToken(new TokenRow(hash("late-token"), secondBatch.getFirst(), now, null));
            return true;
        });
        int holderPid = holder.awaitHeld();

        Future<AdminSessionPruner.Run> run = Parallel.start(() -> pruner.prune(RETENTION, 2, 10));
        LockWaits.awaitWaitingFor(ctx.jdbc(), holderPid);
        assertThat(holder.release()).isTrue();

        assertThatThrownBy(() -> run.get(30, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                .cause().isInstanceOf(DataIntegrityViolationException.class);
        assertThat(present(ctx, firstBatch)).as("the first batch was committed on its own").isZero();
        assertThat(tokensOf(ctx, firstBatch)).isZero();
        assertThat(present(ctx, secondBatch)).as("the failed batch is rolled back").isEqualTo(2);
        assertThat(tokensOf(ctx, secondBatch)).isEqualTo(5);

        ctx.jdbc().sql("DELETE FROM admin_session_token WHERE token_hash = :hash")
                .param("hash", hash("late-token")).update();
        assertThat(pruner.prune(RETENTION, 2, 10)).isEqualTo(new AdminSessionPruner.Run(2, 4, 2, false));
        assertThat(present(ctx, stale)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7971")
    @Test
    @DisplayName("a run stops at its batch limit: 5 prunable families, batches of 2 and a limit of 2 batches delete 4 and report the run as capped; the next run deletes the fifth and is not capped")
    void aRunStopsAtItsBatchLimit(LedgerAppContext ctx) {
        AdminSessionPruner pruner = ctx.bean(AdminSessionPruner.class);
        Instant now = ctx.bean(TestClock.class).instant();
        List<String> stale = stale(ctx, now, 5);

        assertThat(pruner.prune(RETENTION, 2, 2)).isEqualTo(new AdminSessionPruner.Run(4, 8, 2, true));
        assertThat(present(ctx, stale.subList(0, 4))).isZero();
        assertThat(present(ctx, List.of(stale.getLast()))).isEqualTo(1);

        assertThat(pruner.prune(RETENTION, 2, 2)).isEqualTo(new AdminSessionPruner.Run(1, 2, 1, false));
        assertThat(present(ctx, stale)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7972")
    @Test
    @DisplayName("a run refuses a missing retention, a retention under one day, a batch size or a batch limit under 1, and a batch refuses a missing cutoff or a batch size under 1, before anything is deleted; the product run uses the product bounds (500 families a batch, 20 batches a run)")
    void theBoundsAreChecked(LedgerAppContext ctx) {
        AdminSessionPruner pruner = ctx.bean(AdminSessionPruner.class);
        AdminSessionService service = ctx.bean(AdminSessionService.class);
        Instant now = ctx.bean(TestClock.class).instant();
        List<String> stale = stale(ctx, now, 1);

        assertThatThrownBy(() -> pruner.prune(null)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("retention must be at least " + AdminSessionService.MIN_RETENTION);
        assertThatThrownBy(() -> pruner.prune(Duration.ofHours(23))).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("retention must be at least " + AdminSessionService.MIN_RETENTION);
        assertThatThrownBy(() -> pruner.prune(RETENTION, 0, 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("batchSize and maxBatches must be at least 1");
        assertThatThrownBy(() -> pruner.prune(RETENTION, 1, 0)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("batchSize and maxBatches must be at least 1");
        assertThatThrownBy(() -> service.pruneBatch(null, 1)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("cutoff is required");
        assertThatThrownBy(() -> service.pruneBatch(now, 0)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage("batchSize must be at least 1");
        assertThat(present(ctx, stale)).isEqualTo(1);

        assertThat(AdminSessionService.PRUNE_BATCH_SIZE).isEqualTo(500);
        assertThat(AdminSessionService.PRUNE_MAX_BATCHES).isEqualTo(20);
        assertThat(pruner.prune(RETENTION)).isEqualTo(new AdminSessionPruner.Run(1, 2, 1, false));
    }

    /**
     * {@code count} families that expired 31 days and more before {@code now} (one day apart, so the oldest is the first of
     * the list and of the first batch), each with two tokens.
     */
    private static List<String> stale(LedgerAppContext ctx, Instant now, int count) {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Instant expires = now.minus(Duration.ofDays(31L + count - i));
            ids.add(family(ctx, "stale-" + i, expires.minus(Duration.ofDays(1)), expires, null, 2));
        }
        return ids;
    }

    private static String family(LedgerAppContext ctx, String name, Instant created, Instant expires,
            @Nullable Instant revoked,
            int tokens) {
        AdminSessionRepository repository = ctx.bean(AdminSessionRepository.class);
        String id = UUID.randomUUID().toString();
        ctx.txVoid(() -> repository.insertFamily(new FamilyRow(id, OWNER.value(), name, AdminSignInMethod.PASSKEY, null, CLIENT,
                hash(CLIENT), created, created, expires, revoked, revoked == null ? null : OWNER.value(),
                revoked == null ? null : AdminSessionRevocationReason.REVOKED)));
        ctx.txVoid(() -> {
            for (int t = 0; t < tokens; t++) {
                repository.insertToken(new TokenRow(hash(id + "#" + t), id, created, null));
            }
        });
        return id;
    }

    private static long present(LedgerAppContext ctx, List<String> ids) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM admin_session_family WHERE family_id IN (:ids)")
                .param("ids", ids).query(Long.class).single();
    }

    private static long tokensOf(LedgerAppContext ctx, List<String> ids) {
        return ctx.jdbc().sql("SELECT COUNT(*) FROM admin_session_token WHERE family_id IN (:ids)")
                .param("ids", ids).query(Long.class).single();
    }

    private static String hash(String text) {
        return org.veridger.domain.value.Sha256.ofText(text).hex();
    }
}
