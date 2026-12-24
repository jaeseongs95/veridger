// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.SqlBuilder;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.Seed;
import org.veridger.testing.database.LockWaits;

/**
 * The keyed writes of {@link SqlBuilder} run on the PostgreSQL of the tests: the insert that skips a taken key and the upsert,
 * alone and with a second transaction that writes the same key while the first one has not ended (the second waits for the
 * first, seen at {@code pg_blocking_pids}, and goes on once it commits or rolls back), and the transaction stays usable after a
 * skip. The table is {@code test_case_seq}, whose only unique key is its primary key {@code (project_id, kind_code)}. The
 * repositories that moved to the keyed writes and had a race of their own ({@link TestMilestonePin#pin},
 * {@link TestRunRepository#ensureSummary}) are run here the same way. The text of the other products is SqlBuilderTest's.
 */
@VeridgerKind("INT")
@DatabaseTest
class SqlBuilderKeyedWriteTest {

    private static final String TABLE = "test_case_seq";
    private static final List<String> COLUMNS = List.of("project_id", "kind_code", "next_no");
    private static final List<String> KEY = List.of("project_id", "kind_code");
    private static final List<String> UPDATED = List.of("next_no");

    private LedgerTestContext ctx;
    private SqlBuilder sqlBuilder;
    private JdbcClient jdbc;
    private TransactionTemplate tx;
    private String project;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        sqlBuilder = ctx.bean(SqlBuilder.class);
        jdbc = ctx.bean(JdbcClient.class);
        tx = ctx.bean(TransactionTemplate.class);
        project = new Seed(ctx).project().id().value();
    }

    private boolean skip(String kind, long nextNo) {
        return sqlBuilder.generateInsertUnlessKey(TABLE, COLUMNS, KEY).insert(jdbc, statement -> statement
                .param("project_id", project).param("kind_code", kind).param("next_no", nextNo));
    }

    private int upsert(String kind, long nextNo) {
        return jdbc.sql(sqlBuilder.generateUpsert(TABLE, COLUMNS, KEY, UPDATED)).param("project_id", project)
                .param("kind_code", kind).param("next_no", nextNo).update();
    }

    private List<Long> nextNos(String kind) {
        return jdbc.sql("SELECT next_no FROM test_case_seq WHERE project_id = :project AND kind_code = :kind")
                .param("project", project).param("kind", kind).query((rs, _) -> rs.getLong(1)).list();
    }

    /**
     * Runs {@code first} in a transaction that stays open until the second transaction waits for it, then ends it with a commit
     * or a rollback, and returns what {@code second} answered in its own transaction.
     */
    private <T> T whileHeld(Runnable first, boolean commit, Supplier<T> second) throws Exception {
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger holderPid = new AtomicInteger();
        Future<Void> holder = Parallel.start(() -> tx.execute(status -> {
            first.run();
            holderPid.set(LockWaits.backendPid(jdbc));
            written.countDown();
            awaitRelease(release);
            if (!commit) {
                status.setRollbackOnly();
            }
            return null;
        }));
        assertThat(written.await(30, TimeUnit.SECONDS)).isTrue();
        Future<T> waiter = Parallel.start(() -> tx.execute(_ -> second.get()));
        LockWaits.awaitWaitingFor(jdbc, holderPid.get());
        release.countDown();
        holder.get(30, TimeUnit.SECONDS);
        return waiter.get(30, TimeUnit.SECONDS);
    }

    private static void awaitRelease(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).as("released by the test within 30 seconds").isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9809")
    @Test
    @DisplayName("the insert unless the key is taken inserts a new key, skips a taken one without changing its row, and the transaction reads on after the skip")
    void theSkipInsertsThenSkips() {
        assertThat(ctx.tx(() -> skip("UNIT", 3))).isTrue();

        List<Long> afterSkip = ctx.tx(() -> {
            assertThat(skip("UNIT", 9)).isFalse();
            assertThat(skip("SEC", 1)).as("a write after the skip, in the same transaction").isTrue();
            return nextNos("UNIT");
        });

        assertThat(afterSkip).containsExactly(3L);
        assertThat(nextNos("UNIT")).containsExactly(3L);
        assertThat(nextNos("SEC")).containsExactly(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9810")
    @Test
    @DisplayName("the upsert inserts a new key and sets the updated columns of a taken one; one row per key")
    void theUpsertInsertsThenUpdates() {
        assertThat(ctx.tx(() -> upsert("UNIT", 3))).isEqualTo(1);
        assertThat(ctx.tx(() -> upsert("SEC", 1))).isEqualTo(1);
        assertThat(ctx.tx(() -> upsert("UNIT", 8))).isEqualTo(1);

        assertThat(nextNos("UNIT")).containsExactly(8L);
        assertThat(nextNos("SEC")).as("another key is not touched").containsExactly(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9811")
    @Test
    @DisplayName("a skip of a key that a transaction in flight inserted waits for it: after its commit it skips and its transaction stays usable, after its rollback it inserts")
    void theSkipWaitsForTheKeyInFlight() throws Exception {
        List<Long> seen = whileHeld(() -> assertThat(skip("UNIT", 3)).isTrue(), true, () -> {
            assertThat(skip("UNIT", 9)).isFalse();
            return nextNos("UNIT");
        });
        assertThat(seen).as("the row of the transaction that won, read after the skip").containsExactly(3L);

        boolean inserted = whileHeld(() -> assertThat(skip("SEC", 3)).isTrue(), false, () -> skip("SEC", 9));
        assertThat(inserted).isTrue();
        assertThat(nextNos("SEC")).containsExactly(9L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9812")
    @Test
    @DisplayName("an upsert of a key that a transaction in flight inserted waits for it and, after its commit, updates that row instead of failing: the later write is the row")
    void theUpsertWaitsForTheKeyInFlight() throws Exception {
        int updated = whileHeld(() -> upsert("UNIT", 5), true, () -> upsert("UNIT", 7));

        assertThat(updated).isEqualTo(1);
        assertThat(nextNos("UNIT")).containsExactly(7L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9813")
    @Test
    @DisplayName("two pins of a milestone without a summary row at once: the second waits for the row the first inserts and, once it commits, pins that row; its transaction stays usable")
    void twoPinsCreateTheSummaryRowOnce() throws Exception {
        String milestone = project + "|pin";
        ctx.txVoid(() -> ctx.bean(MilestoneRepository.class).insert(project, milestone, "pin", null));
        TestMilestonePin pin = ctx.bean(TestMilestonePin.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);

        TestRunRepository.Summary seen = whileHeld(() -> pin.pin(project, milestone), true, () -> {
            pin.pin(project, milestone);
            return runs.summary(project, milestone).orElseThrow();
        });

        assertThat(seen.version()).isZero();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = :project AND milestone_id = :milestone")
                .param("project", project).param("milestone", milestone).query(Long.class).single()).isEqualTo(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9814")
    @Test
    @DisplayName("two ensures of a missing summary row at once: the second waits for the row the first inserts and returns it once that one commits, instead of failing at the key")
    void twoEnsuresOfASummaryReturnTheOneRow() throws Exception {
        String milestone = project + "|ensure";
        ctx.txVoid(() -> ctx.bean(MilestoneRepository.class).insert(project, milestone, "ensure", null));
        TestRunRepository runs = ctx.bean(TestRunRepository.class);

        TestRunRepository.Summary second = whileHeld(() -> runs.ensureSummary(project, milestone), true,
                () -> runs.ensureSummary(project, milestone));

        assertThat(second).isEqualTo(new TestRunRepository.Summary(project, milestone, 0, 0, 0, 0, 0, 0L, 0L));
    }
}
