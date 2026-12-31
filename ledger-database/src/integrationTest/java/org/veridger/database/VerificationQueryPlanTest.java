// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.Counter;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.KeysetPage;
import org.veridger.database.repository.VerificationQueryRepository;
import org.veridger.database.repository.VerificationQueryRepository.Counts;
import org.veridger.database.repository.VerificationQueryRepository.Filter;
import org.veridger.database.repository.VerificationQueryRepository.Row;
import org.veridger.database.repository.VerificationRepository;
import org.veridger.database.repository.VerificationRepository.Item;
import org.veridger.database.repository.VerificationRepository.Stored;
import org.veridger.database.repository.VerificationRepository.Target;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.Task;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.CheckOutcome;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;
import org.veridger.domain.rule.VerificationVerdict;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.JsonDocument;
import org.veridger.domain.value.MaxRows;
import org.veridger.domain.value.OperationKey;

/**
 * Verifies query correctness, single-pass count aggregation, and PostgreSQL EXPLAIN (ANALYZE, BUFFERS) index plans
 * on 1,000+ verification records (no quadratic sequential scan of {@code verification_target}).
 */
@VeridgerKind("INT")
@DatabaseTest
@Slf4j
class VerificationQueryPlanTest {
    private static final Instant T0 = Instant.parse("2026-12-08T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0168")
    @Test
    @DisplayName("latestOnly verification page and counts avoid Seq Scan on verification_target and aggregate counts in one record scan on 1,000+ records")
    void latestOnlyUsesTargetIndexesAndSinglePassCountsOnThousandRecords() {
        // the unfiltered plans and their buffer counts span every record of the database: a database of its own
        try (LedgerTestContext ctx = LedgerTestContext.create()) {
            Seed seed = new Seed(ctx);
            Project project = seed.project();
            VerificationRepository verifications = ctx.bean(VerificationRepository.class);
            VerificationQueryRepository queries = ctx.bean(VerificationQueryRepository.class);
            HistoryRepository history = ctx.bean(HistoryRepository.class);
            IdAllocator ids = ctx.bean(IdAllocator.class);
            org.springframework.jdbc.core.simple.JdbcClient jdbc = ctx.bean(org.springframework.jdbc.core.simple.JdbcClient.class);

            int taskCount = 50;
            int recordsPerTask = 20;
            String firstTaskId = ctx.tx(() -> {
                long verNo = 0;
                String taskZeroId = null;
                for (int t = 0; t < taskCount; t++) {
                    Task task = seed.task(project, t + 1L, "Perf task " + t);
                    if (t == 0) {
                        taskZeroId = task.id().value();
                    }
                    for (int r = 0; r < recordsPerTask; r++) {
                        verNo++;
                        String verId = project.code().value() + "-VER-" + String.format("%04d", verNo);
                        Instant at = T0.plusSeconds(verNo);
                        VerificationVerdict verdict = (r % 2 == 0) ? VerificationVerdict.FAIL : VerificationVerdict.PASS;
                        CheckOutcome outcome = (r % 2 == 0) ? CheckOutcome.FAIL : CheckOutcome.PASS;
                        verifications.insert(
                                new Stored(verId, project.id().value(), verNo, verdict, "checked", "pg18", at, at,
                                        "claude:perf"),
                                List.of(new Target(DeliverableTarget.TASK, task.id().value())),
                                List.of(new Item(1, "check", "run", "ok", "ok", outcome)),
                                List.of());
                        history.insert(new HistoryEntry(ids.next(Counter.HISTORY), at, AuthorId.of("claude:perf"),
                                "ledger_author", ActorAssurance.DECLARED, HistoryEntity.VERIFICATION, verId,
                                HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null, "perf seed record",
                                null, null, null, new OperationKey(UUID.randomUUID().toString()), null, null, null,
                                project.id().value()));
                    }
                }
                // Add one extra record on task 0 so total is 1,001 records across 50 tasks.
                verNo++;
                String extraId = project.code().value() + "-VER-" + String.format("%04d", verNo);
                Instant extraAt = T0.plusSeconds(verNo);
                verifications.insert(
                        new Stored(extraId, project.id().value(), verNo, VerificationVerdict.PASS, "checked", "pg18",
                                extraAt, extraAt, "claude:perf"),
                        List.of(new Target(DeliverableTarget.TASK, taskZeroId)),
                        List.of(new Item(1, "check", "run", "ok", "ok", CheckOutcome.PASS)),
                        List.of());
                history.insert(new HistoryEntry(ids.next(Counter.HISTORY), extraAt, AuthorId.of("claude:perf"),
                        "ledger_author", ActorAssurance.DECLARED, HistoryEntity.VERIFICATION, extraId,
                        HistoryOp.CREATE, null, null, JsonDocument.EMPTY_OBJECT, null, "perf seed record",
                        null, null, null, new OperationKey(UUID.randomUUID().toString()), null, null, null,
                        project.id().value()));
                return taskZeroId;
            });
            assertThat(firstTaskId).isNotBlank();

            jdbc.sql("ANALYZE verification").update();
            jdbc.sql("ANALYZE verification_target").update();
            jdbc.sql("ANALYZE verification_retraction").update();
            jdbc.sql("ANALYZE history").update();

            Filter latestProjectFilter = new Filter(project.id().value(), null, List.of(), null, List.of(), null, null, true);
            Filter latestGlobalFilter = new Filter(null, null, List.of(), null, List.of(), null, null, true);

            ctx.spy().clear();
            KeysetPage<Row> page = queries.page(latestProjectFilter, MaxRows.DEFAULT, null);
            Counts counts = queries.counts(latestProjectFilter);
            List<String> executedSql = ctx.spy().statements();

            assertThat(page.rows()).hasSize(taskCount);
            assertThat(counts.passed()).isEqualTo(taskCount);
            assertThat(counts.failed()).isZero();
            assertThat(counts.retracted()).isZero();
            // counts() runs exactly 1 record-aggregate query + 1 waiver count query (down from 3 record scans + 1 waiver).
            long verificationCountQueries = executedSql.stream()
                    .filter(s -> s.contains("FROM verification v LEFT JOIN verification_retraction vr"))
                    .count();
            assertThat(verificationCountQueries).isEqualTo(1L);

            // 1. Global latestOnly page on 1,001 records: no quadratic (loops > 1) Seq Scan on verification_target.
            ctx.spy().clear();
            queries.page(latestGlobalFilter, MaxRows.DEFAULT, null);
            List<String> pagePlan = explain(ctx, pageStatement(ctx));
            String pagePlanText = String.join("\n", pagePlan);
            LOG.info("EXPLAIN (ANALYZE, BUFFERS) global latestOnly page:\n{}", pagePlanText);

            assertNoRepeatedTargetSeqScan(pagePlan, "global latestOnly page");
            assertThat(rootSharedBuffers(pagePlan))
                    .as("global latestOnly page shared buffer hits must stay O(N) well below quadratic scans")
                    .isLessThanOrEqualTo(2_000L);

            // 2. Global latestOnly counts on 1,001 records: single aggregate query, linear buffer hits.
            ctx.spy().clear();
            queries.counts(latestGlobalFilter);
            String globalCountSql = ctx.spy().statements().stream()
                    .filter(s -> s.contains("FROM verification v LEFT JOIN verification_retraction vr"))
                    .findFirst().orElseThrow();

            List<String> countPlan = explain(ctx, globalCountSql);
            String countPlanText = String.join("\n", countPlan);
            LOG.info("EXPLAIN (ANALYZE, BUFFERS) global latestOnly counts:\n{}", countPlanText);

            assertNoRepeatedTargetSeqScan(countPlan, "global latestOnly counts");
            assertThat(rootSharedBuffers(countPlan))
                    .as("global latestOnly counts shared buffer hits must stay O(N)")
                    .isLessThanOrEqualTo(500L);

            // 3. Single-target latestOnly page uses ix_vt_task with zero Seq Scan on verification_target.
            Filter singleTargetFilter = new Filter(null, firstTaskId, List.of(DeliverableTarget.TASK), null, List.of(), null, null,
                    true);
            ctx.spy().clear();
            KeysetPage<Row> singlePage = queries.page(singleTargetFilter, MaxRows.DEFAULT, null);
            assertThat(singlePage.rows()).hasSize(1);
            List<String> singlePlan = explain(ctx, pageStatement(ctx));
            String singlePlanText = String.join("\n", singlePlan);
            LOG.info("EXPLAIN (ANALYZE, BUFFERS) single-target latestOnly page:\n{}", singlePlanText);
            assertThat(singlePlanText).contains("ix_vt_task");
            assertThat(singlePlanText).doesNotContain("Seq Scan on verification_target");

            // 4. Global unfiltered page uses V40 global ordering index ix_verification_rec.
            ctx.spy().clear();
            queries.page(Filter.NONE, MaxRows.DEFAULT, null);
            List<String> unfilteredPlan = explain(ctx, pageStatement(ctx));
            String unfilteredPlanText = String.join("\n", unfilteredPlan);
            LOG.info("EXPLAIN (ANALYZE, BUFFERS) global unfiltered page:\n{}", unfilteredPlanText);
            assertThat(unfilteredPlanText).contains("ix_verification_rec");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0167")
    @Test
    @DisplayName("latestOnly fallback for historyless records breaks equal recorded_at ties by ver_no DESC before id DESC")
    void historylessFallbackTieBreaksByVerNoBeforeId(LedgerTestContext ctx) {
        Seed seed = new Seed(ctx);
        Project project = seed.project();
        VerificationRepository verifications = ctx.bean(VerificationRepository.class);
        VerificationQueryRepository queries = ctx.bean(VerificationQueryRepository.class);

        Task task = ctx.tx(() -> seed.task(project, 1L, "Tie-break task"));
        String lowerVerHigherId = "ZZZ-" + project.code().value();
        String higherVerLowerId = "AAA-" + project.code().value();
        List<Target> theTask = List.of(new Target(DeliverableTarget.TASK, task.id().value()));

        ctx.txVoid(() -> {
            verifications.insert(
                    new Stored(lowerVerHigherId, project.id().value(), 1L, VerificationVerdict.FAIL, "older ver_no",
                            "pg", T0, T0, "claude:tie"),
                    theTask,
                    List.of(new Item(1, "check", "run", "fail", "fail", CheckOutcome.FAIL)),
                    List.of());
            verifications.insert(
                    new Stored(higherVerLowerId, project.id().value(), 2L, VerificationVerdict.PASS, "newer ver_no",
                            "pg", T0, T0, "claude:tie"),
                    theTask,
                    List.of(new Item(1, "check", "run", "ok", "ok", CheckOutcome.PASS)),
                    List.of());
        });

        Filter singleTargetLatest = new Filter(null, task.id().value(), List.of(DeliverableTarget.TASK), null, List.of(), null,
                null,
                true);
        KeysetPage<Row> page = queries.page(singleTargetLatest, MaxRows.DEFAULT, null);
        Counts counts = queries.counts(singleTargetLatest);
        String repoWinner = verifications.latestStanding(DeliverableTarget.TASK, task.id().value())
                .orElseThrow().id();

        assertThat(repoWinner).isEqualTo(higherVerLowerId);
        assertThat(page.rows()).extracting(Row::id).containsExactly(higherVerLowerId);
        assertThat(counts.passed()).isEqualTo(1L);
        assertThat(counts.failed()).isZero();
    }

    /** The statement of a page of records that the repository ran since the spy was last cleared. */
    private static String pageStatement(LedgerTestContext ctx) {
        return ctx.spy().statements().stream()
                .filter(s -> s.startsWith("SELECT v.id, v.project_id"))
                .findFirst().orElseThrow();
    }

    /** The plan of a statement that the repository ran last with these values. */
    private static List<String> explain(LedgerTestContext ctx, String sql) {
        org.springframework.jdbc.core.simple.JdbcClient.StatementSpec spec = ctx.bean(
                org.springframework.jdbc.core.simple.JdbcClient.class).sql("EXPLAIN (ANALYZE, BUFFERS) " + sql);
        for (var value : ctx.spy().valuesOf(sql).entrySet()) {
            spec = spec.param(value.getKey(), value.getValue());
        }
        return spec.query((rs, _) -> rs.getString(1)).list();
    }

    private static void assertNoRepeatedTargetSeqScan(List<String> planLines, String label) {
        for (String line : planLines) {
            if (line.contains("Seq Scan on verification_target")) {
                assertThat(line)
                        .as("%s must not execute verification_target Seq Scan inside a loop", label)
                        .contains("loops=1)");
            }
        }
    }

    private static long rootSharedBuffers(List<String> planLines) {
        java.util.regex.Pattern buffers = java.util.regex.Pattern.compile("Buffers: shared hit=(\\d+)(?: read=(\\d+))?");
        for (String line : planLines) {
            java.util.regex.Matcher m = buffers.matcher(line);
            if (m.find()) {
                long hit = Long.parseLong(m.group(1));
                long read = m.group(2) == null ? 0L : Long.parseLong(m.group(2));
                return hit + read;
            }
        }
        throw new AssertionError("No root Buffers line found in EXPLAIN output:\n" + String.join("\n", planLines));
    }
}
