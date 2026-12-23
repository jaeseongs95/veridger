// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestRunRepository.Result;
import org.veridger.database.repository.TestRunRepository.Run;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
import org.veridger.database.time.UtcTime;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.Sha256;

/**
 * Verifies exact window boundaries, CI vs non-CI filtering, {@code linked_seq} cutoffs, and PostgreSQL
 * {@code EXPLAIN (ANALYZE, BUFFERS)} indexed top-N plans for {@link TestRunRepository#flakyInWindow}.
 */
@VeridgerKind("INT")
@DatabaseTest
class FlakyWindowQueryPlanTest {

    private static final Logger LOG = LoggerFactory.getLogger(FlakyWindowQueryPlanTest.class);
    private static final Instant T0 = Instant.parse("2026-12-21T00:00:00Z");
    private static final String SHA = "c".repeat(64);
    /** An executed index scan of the results in a plan: one loop is one probe. */
    private static final Pattern RESULT_PROBES = Pattern.compile("Scan using \\w+ on test_result\\b.*\\bloops=(\\d+)\\)");
    private static final Pattern BUFFERS = Pattern.compile("Buffers: shared hit=(\\d+)(?: read=(\\d+))?");

    @Test
    @DisplayName("flakyInWindow uses partial publish_seq DESC indexes and bounded lookups of the results without Seq Scan or Sort across 200 mixed CI and non-CI runs")
    void flakyInWindowUsesIndexedLateralTopNWithoutSeqScanOrSort(LedgerTestContext ctx) {
        Project project = new Seed(ctx).project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-flaky-plan-" + UUID.randomUUID().toString().substring(0, 8);
        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        JdbcClient jdbc = ctx.bean(JdbcClient.class);

        int caseCount = 50;
        int totalPublishedRuns = 200;
        int newestCiRuns = 20;
        int window = 5;

        List<String> caseIds = new ArrayList<>(caseCount);
        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "plan");
            long linkedSeq = runs.ensureSummary(pid, msId).publishSeq();
            List<TestCaseRepository.Case> batchCases = new ArrayList<>(caseCount);
            List<TestCaseRepository.MilestoneLink> batchLinks = new ArrayList<>(caseCount);
            for (int i = 1; i <= caseCount; i++) {
                String id = String.format(Locale.ROOT, "%s-TC-UNIT-%04d", code, i);
                String ref = "pkg.FlakyPlan.t" + i + "()";
                String hash = Sha256.ofText(ref).hex();
                caseIds.add(id);
                batchCases.add(new TestCaseRepository.Case(id, pid, "UNIT", i, i, "Case " + i, "Purpose " + i,
                        null, null, null, null, null, null, TestCasePriority.P2, ref, hash, hash, "junit5", null, null,
                        TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
                batchLinks.add(new TestCaseRepository.MilestoneLink(pid, id, msId, false, linkedSeq,
                        Seed.ALICE.value(), T0));
            }
            cases.insertCases(batchCases);
            cases.linkCases(batchLinks);

            // Runs 1..180 alternate LOCAL/CI (with LOCAL runs 176..180 having flaky=true on even indices),
            // and runs 181..200 are all CI (flaky=true on odd indices) so includeCi=false must skip all 20 newest CI runs.
            for (int r = 1; r <= totalPublishedRuns; r++) {
                TestRunSource source = (r > totalPublishedRuns - newestCiRuns || r % 2 == 0)
                        ? TestRunSource.CI : TestRunSource.LOCAL;
                boolean flakyRun = source == TestRunSource.CI ? (r % 2 == 1 || r >= 198) : r >= 175;
                String runId = String.format(Locale.ROOT, "%s-TR-%04d", code, r);
                Instant at = T0.plusSeconds(r);
                Run run = new Run(runId, pid, msId, r, "rk-plan-" + r, SHA, "linux", source,
                        source == TestRunSource.CI ? "sub" : null,
                        source == TestRunSource.CI ? "main" : null,
                        source == TestRunSource.CI ? "abc" : null,
                        1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), at, null, 0);
                runs.insertRun(run);
                List<Result> results = new ArrayList<>(caseCount);
                for (int i = 0; i < caseCount; i++) {
                    boolean flaky = flakyRun && ((source == TestRunSource.CI) ? (i % 2 == 1) : (i % 2 == 0));
                    results.add(new Result(caseIds.get(i), 1, TestOutcome.PASS, flaky, flaky ? 2 : 1, 5L, null));
                }
                runs.insertResults(runId, results);
                long seq = runs.nextPublishSeq(runs.summary(pid, msId).orElseThrow());
                runs.publish(run, seq, caseCount, 0, 0, 0, 0, at);
            }
            // Unpublished OPEN run must never affect flakyInWindow.
            Run openRun = new Run(code + "-TR-9999", pid, msId, 9999, "rk-open", SHA, "linux", TestRunSource.LOCAL,
                    null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0,
                    Seed.ALICE.value(), T0.plusSeconds(9999), null, 0);
            runs.insertRun(openRun);
            runs.insertResults(openRun.id(),
                    caseIds.stream().map(id -> new Result(id, 1, TestOutcome.PASS, true, 2, 5L, null)).toList());
        });

        jdbc.sql("ANALYZE test_run").update();
        jdbc.sql("ANALYZE test_result").update();
        jdbc.sql("ANALYZE test_case_milestone").update();

        // Newest 5 published runs (196..200) are all CI; runs 198, 199, 200 and 197 (odd) are flaky on odd case indices.
        ctx.spy().clear();
        Map<String, Integer> allCounts = runs.flakyInWindow(pid, msId, caseIds, window, true);
        String allSql = ctx.spy().statements().stream()
                .filter(s -> s.contains("CROSS JOIN LATERAL") && !s.contains("source <> 'CI'"))
                .findFirst().orElseThrow();
        assertThat(allCounts.get(caseIds.get(0))).isZero();
        assertThat(allCounts.get(caseIds.get(1))).isEqualTo(4);

        List<String> allPlan = explainPlan(jdbc, allSql, pid, msId, window, caseIds);
        String allPlanText = String.join("\n", allPlan);
        LOG.info("EXPLAIN (ANALYZE, BUFFERS) flakyInWindow(includeCi=true):\n{}", allPlanText);
        assertBoundedLateralPlan(allPlan, "includeCi=true", "ix_trun_proj_ms_pub", caseCount, window);

        // Newest 5 published non-CI runs are odd runs 171, 173, 175, 177, 179; runs 175, 177, 179 are flaky on even case indices.
        ctx.spy().clear();
        Map<String, Integer> nonCiCounts = runs.flakyInWindow(pid, msId, caseIds, window, false);
        String nonCiSql = ctx.spy().statements().stream()
                .filter(s -> s.contains("CROSS JOIN LATERAL") && s.contains("source <> 'CI'"))
                .findFirst().orElseThrow();
        assertThat(nonCiCounts.get(caseIds.get(0))).isEqualTo(3);
        assertThat(nonCiCounts.get(caseIds.get(1))).isZero();

        List<String> nonCiPlan = explainPlan(jdbc, nonCiSql, pid, msId, window, caseIds);
        String nonCiPlanText = String.join("\n", nonCiPlan);
        LOG.info("EXPLAIN (ANALYZE, BUFFERS) flakyInWindow(includeCi=false):\n{}", nonCiPlanText);
        assertBoundedLateralPlan(nonCiPlan, "includeCi=false", "ix_trun_proj_ms_pub_nonci", caseCount, window);
    }

    @Test
    @DisplayName("flakyInWindow finds the results that a case has only in runs older than the newest ones it looks into first, and counts none twice")
    void flakyInWindowReadsTheResultsBehindTheNewestRuns(LedgerTestContext ctx) {
        Project project = new Seed(ctx).project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-flaky-old-" + UUID.randomUUID().toString().substring(0, 8);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        List<String> ids = seedCases(ctx, project, msId, 4);
        String old = ids.get(0);
        String oldAndNewest = ids.get(1);
        String acrossTheLimit = ids.get(2);
        String always = ids.get(3);
        int newest = TestRunRepository.RECENT_RUNS + 5;
        // the runs looked into first are 6 to the newest one, so 6 is the last of them and 5 the first behind them
        ctx.txVoid(() -> {
            for (int no = 1; no <= newest; no++) {
                List<Result> results = new ArrayList<>(List.of(pass(always)));
                if (no <= 3) {
                    results.add(no == 2 ? pass(old) : flaky(old));
                }
                if (no == 5 || no == newest) {
                    results.add(flaky(oldAndNewest));
                }
                if (no == 5 || no == 6) {
                    results.add(flaky(acrossTheLimit));
                }
                publishRun(runs, pid, msId, code, no, TestRunSource.LOCAL, results);
            }
        });

        for (boolean includeCi : new boolean[] {true, false}) {
            assertThat(runs.flakyInWindow(pid, msId, ids, 1, includeCi))
                    .isEqualTo(Map.of(old, 1, oldAndNewest, 1, acrossTheLimit, 1, always, 0));
            assertThat(runs.flakyInWindow(pid, msId, ids, 2, includeCi))
                    .isEqualTo(Map.of(old, 1, oldAndNewest, 2, acrossTheLimit, 2, always, 0));
            assertThat(runs.flakyInWindow(pid, msId, ids, 3, includeCi))
                    .isEqualTo(Map.of(old, 2, oldAndNewest, 2, acrossTheLimit, 2, always, 0));
        }
    }

    @Test
    @DisplayName("over 1,000 runs and 2,000 cases, of which 1,900 take part in one run of 50, flakyInWindow probes no case in more than the newest runs, reads only the cases without a full window from their own results, and counts right")
    void flakyInWindowStaysBoundedForCasesThatTakePartInFewRuns(LedgerTestContext ctx) {
        Project project = new Seed(ctx).project();
        String pid = project.id().value();
        String msId = "ms-flaky-many-" + UUID.randomUUID().toString().substring(0, 8);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        JdbcClient jdbc = ctx.bean(JdbcClient.class);
        int runCount = 1000;
        int dense = 100;
        int caseCount = 2000;
        int window = 20;
        List<String> ids = seedCases(ctx, project, msId, caseCount);
        // every second run is of CI; a dense case takes part in every run, a sparse one in each fiftieth
        ctx.txVoid(() -> {
            jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                    + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                    + "created_by, created_at, published_at, version) SELECT :project || '-many-' || r, :project, :milestone, r, "
                    + "'many-' || r, :sha, CASE WHEN MOD(r, 2) = 0 THEN 'CI' ELSE 'LOCAL' END, 1, 'PUBLISHED', r, 0, 0, 0, 0, 0, "
                    + ":author, CAST(:at AS TIMESTAMP), CAST(:at AS TIMESTAMP), 1 FROM generate_series(1, :runs) AS r")
                    .param("project", pid).param("milestone", msId).param("sha", SHA).param("author", Seed.ALICE.value())
                    .param("at", UtcTime.toDb(T0)).param("runs", runCount).update();
            jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                    + "SELECT :project || '-many-' || r, tc.id, 1, 'PASS', CASE WHEN MOD(r + tc.case_no, 3) = 0 THEN 1 ELSE 0 END, 1 "
                    + "FROM test_case tc CROSS JOIN generate_series(1, :runs) AS r WHERE tc.project_id = :project "
                    + "AND (tc.case_no <= :dense OR MOD(r + tc.case_no, 50) = 0)")
                    .param("project", pid).param("runs", runCount).param("dense", dense).update();
        });
        jdbc.sql("ANALYZE test_run").update();
        jdbc.sql("ANALYZE test_result").update();
        jdbc.sql("ANALYZE test_case_milestone").update();

        for (boolean includeCi : new boolean[] {true, false}) {
            Map<String, Integer> expected = new HashMap<>();
            for (int no = 1; no <= caseCount; no++) {
                int found = 0;
                int flaky = 0;
                for (int r = runCount; r >= 1 && found < window; r--) {
                    if ((includeCi || r % 2 == 1) && (no <= dense || (r + no) % 50 == 0)) {
                        found++;
                        flaky += (r + no) % 3 == 0 ? 1 : 0;
                    }
                }
                if (found > 0) {
                    expected.put(ids.get(no - 1), flaky);
                }
            }
            ctx.spy().clear();

            assertThat(runs.flakyInWindow(pid, msId, ids, window, includeCi)).isEqualTo(expected);

            List<String> statements = List.copyOf(ctx.spy().statements());
            List<String> newestRuns = statements.stream().filter(s -> s.contains("CROSS JOIN LATERAL")).toList();
            List<String> ownResults = statements.stream().filter(s -> s.contains("PARTITION BY r.case_id")).toList();
            assertThat(newestRuns).hasSize(caseCount / InLists.CHUNK_SIZE);
            // each of them binds the project, the milestone and the window besides the ids
            assertThat(ownResults.stream().mapToLong(s -> s.chars().filter(c -> c == '?').count() - 3).sum())
                    .as("only the sparse cases are read from their own results").isEqualTo(caseCount - dense);
            List<String> plan = explainPlan(jdbc, newestRuns.getFirst(), pid, msId, window, ids.subList(0, InLists.CHUNK_SIZE));
            LOG.info("EXPLAIN (ANALYZE, BUFFERS) flakyInWindow over sparse cases (includeCi={}):\n{}", includeCi,
                    String.join("\n", plan));
            assertBoundedLateralPlan(plan, "sparse, includeCi=" + includeCi,
                    includeCi ? "ix_trun_proj_ms_pub" : "ix_trun_proj_ms_pub_nonci", InLists.CHUNK_SIZE,
                    TestRunRepository.RECENT_RUNS);
        }
    }

    /** The milestone with {@code count} cases linked to it from its start, numbered from 1; returns their ids in that order. */
    private static List<String> seedCases(LedgerTestContext ctx, Project project, String msId, int count) {
        String pid = project.id().value();
        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        List<TestCaseRepository.Case> added = new ArrayList<>(count);
        List<TestCaseRepository.MilestoneLink> links = new ArrayList<>(count);
        for (int i = 1; i <= count; i++) {
            String id = String.format(Locale.ROOT, "%s-TC-UNIT-%04d", project.code().value(), i);
            String ref = "pkg.FlakyWindow.t" + i + "()";
            String hash = Sha256.ofText(ref).hex();
            added.add(new TestCaseRepository.Case(id, pid, "UNIT", i, i, "Case " + i, "Purpose " + i, null, null, null,
                    null, null, null, TestCasePriority.P2, ref, hash, hash, "junit5", null, null, TestCaseState.ACTIVE, 0,
                    Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
            links.add(new TestCaseRepository.MilestoneLink(pid, id, msId, false, 0, Seed.ALICE.value(), T0));
        }
        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "flaky window");
            ctx.bean(TestRunRepository.class).ensureSummary(pid, msId);
            cases.insertCases(added);
            cases.linkCases(links);
        });
        return added.stream().map(TestCaseRepository.Case::id).toList();
    }

    @Test
    @DisplayName("flakyInWindow honors exact window size, excludes older window+1 failures, separates CI vs non-CI, enforces linked_seq, and ignores unpublished runs and non-positive windows")
    void flakyInWindowBoundariesCiNonCiAndLinkedSeq(LedgerTestContext ctx) {
        Project project = new Seed(ctx).project();
        String pid = project.id().value();
        String code = project.code().value();
        String msId = "ms-flaky-bound-" + UUID.randomUUID().toString().substring(0, 8);
        TestCaseRepository cases = ctx.bean(TestCaseRepository.class);
        TestRunRepository runs = ctx.bean(TestRunRepository.class);

        String c1 = code + "-TC-UNIT-0001";
        String c2 = code + "-TC-UNIT-0002";
        String c3 = code + "-TC-UNIT-0003";
        List<String> allIds = List.of(c1, c2, c3);

        long[] seqs = new long[6];
        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "boundary");
            long linkedSeq = runs.ensureSummary(pid, msId).publishSeq();
            List<TestCaseRepository.Case> batchCases = new ArrayList<>();
            List<TestCaseRepository.MilestoneLink> batchLinks = new ArrayList<>();
            for (int i = 0; i < allIds.size(); i++) {
                String id = allIds.get(i);
                String ref = "pkg.FlakyBound.t" + (i + 1) + "()";
                String hash = Sha256.ofText(ref).hex();
                batchCases.add(new TestCaseRepository.Case(id, pid, "UNIT", i + 1, i + 1, "Case " + (i + 1),
                        "Purpose " + (i + 1), null, null, null, null, null, null, TestCasePriority.P2, ref, hash, hash, "junit5",
                        null, null, TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
                batchLinks.add(new TestCaseRepository.MilestoneLink(pid, id, msId, false, linkedSeq,
                        Seed.ALICE.value(), T0));
            }
            cases.insertCases(batchCases);
            cases.linkCases(batchLinks);

            // Seq 1: LOCAL flaky(c1, c2)
            // Seq 2: LOCAL non-flaky(c1), flaky(c2)
            // Seq 3: CI    flaky(c1)
            // Seq 4: LOCAL flaky(c1, c2)
            // Seq 5: CI    non-flaky(c1), flaky(c2)
            // Open : LOCAL flaky(c1, c2) - must be ignored
            seqs[1] = publishRun(runs, pid, msId, code, 1, TestRunSource.LOCAL, List.of(flaky(c1), flaky(c2)));
            seqs[2] = publishRun(runs, pid, msId, code, 2, TestRunSource.LOCAL, List.of(pass(c1), flaky(c2)));
            seqs[3] = publishRun(runs, pid, msId, code, 3, TestRunSource.CI, List.of(flaky(c1)));
            seqs[4] = publishRun(runs, pid, msId, code, 4, TestRunSource.LOCAL, List.of(flaky(c1), flaky(c2)));
            seqs[5] = publishRun(runs, pid, msId, code, 5, TestRunSource.CI, List.of(pass(c1), flaky(c2)));

            Run open = new Run(code + "-TR-0006", pid, msId, 6, "rk-bound-6", SHA, "linux", TestRunSource.LOCAL,
                    null, null, null, 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(),
                    T0.plusSeconds(6), null, 0);
            runs.insertRun(open);
            runs.insertResults(open.id(), List.of(flaky(c1), flaky(c2)));
        });

        // Empty ids and non-positive windows return empty without database errors.
        assertThat(runs.flakyInWindow(pid, msId, List.of(), 3, true)).isEmpty();
        assertThat(runs.flakyInWindow(pid, msId, allIds, 0, true)).isEmpty();
        assertThat(runs.flakyInWindow(pid, msId, allIds, -1, false)).isEmpty();

        // includeCi=true, window=3 -> seq 5(pass), seq 4(flaky), seq 3(flaky) => c1=2 (seq 1 excluded); c3 absent.
        assertThat(runs.flakyInWindow(pid, msId, allIds, 3, true))
                .containsEntry(c1, 2)
                .containsEntry(c2, 3)
                .doesNotContainKey(c3);

        // includeCi=true, window=1 -> seq 5(pass) => c1=0, c2=1.
        assertThat(runs.flakyInWindow(pid, msId, allIds, 1, true))
                .containsEntry(c1, 0)
                .containsEntry(c2, 1)
                .doesNotContainKey(c3);

        // includeCi=false, window=3 -> seq 4(flaky), seq 2(pass), seq 1(flaky) => c1=2.
        assertThat(runs.flakyInWindow(pid, msId, allIds, 3, false))
                .containsEntry(c1, 2)
                .containsEntry(c2, 3)
                .doesNotContainKey(c3);

        // includeCi=false, window=2 -> seq 4(flaky), seq 2(pass) => c1=1 (seq 1 is exact window+1 and excluded).
        assertThat(runs.flakyInWindow(pid, msId, allIds, 2, false))
                .containsEntry(c1, 1)
                .containsEntry(c2, 2)
                .doesNotContainKey(c3);

        // Strict publish_seq > linked_seq: relinking c2 at seq 4 excludes seq 4 and earlier.
        ctx.txVoid(() -> cases.updateMilestoneLink(pid, c2, msId, false, seqs[4], Seed.ALICE.value(), T0.plusSeconds(10)));
        assertThat(runs.flakyInWindow(pid, msId, List.of(c2), 5, true)).containsEntry(c2, 1);
        assertThat(runs.flakyInWindow(pid, msId, List.of(c2), 5, false)).doesNotContainKey(c2);
    }

    private static long publishRun(TestRunRepository runs, String pid, String msId, String code, int no,
            TestRunSource source, List<Result> results) {
        String runId = String.format(Locale.ROOT, "%s-TR-%04d", code, no);
        Instant at = T0.plusSeconds(no);
        Run run = new Run(runId, pid, msId, no, "rk-bound-" + no, SHA, "linux", source,
                source == TestRunSource.CI ? "sub" : null,
                source == TestRunSource.CI ? "main" : null,
                source == TestRunSource.CI ? "abc" : null,
                1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), at, null, 0);
        runs.insertRun(run);
        runs.insertResults(runId, results);
        long seq = runs.nextPublishSeq(runs.summary(pid, msId).orElseThrow());
        runs.publish(run, seq, results.size(), 0, 0, 0, 0, at);
        return seq;
    }

    private static Result pass(String caseId) {
        return new Result(caseId, 1, TestOutcome.PASS, false, 1, 5L, null);
    }

    private static Result flaky(String caseId) {
        return new Result(caseId, 1, TestOutcome.PASS, true, 2, 5L, null);
    }

    private static List<String> explainPlan(JdbcClient jdbc, String sql, String project, String milestone, int window,
            List<String> caseIds) {
        JdbcClient.StatementSpec spec = jdbc.sql("EXPLAIN (ANALYZE, BUFFERS) " + sql);
        int idx = 1;
        spec = spec.param(idx++, project);
        spec = spec.param(idx++, milestone);
        spec = spec.param(idx++, TestRunRepository.RECENT_RUNS);
        spec = spec.param(idx++, window);
        spec = spec.param(idx++, project);
        spec = spec.param(idx++, milestone);
        for (String caseId : caseIds) {
            spec = spec.param(idx++, caseId);
        }
        return spec.query((rs, _) -> rs.getString(1)).list();
    }

    /**
     * The plan probes the results by an index, for each case in at most {@code runsPerCase} runs. The flag of a run is a scalar
     * subquery that is both selected and tested for null, which the planner evaluates once for each use.
     */
    private static void assertBoundedLateralPlan(List<String> plan, String label, String expectedRunIndex,
            int caseCount, int runsPerCase) {
        long maxResultProbes = 2L * caseCount * runsPerCase;
        String text = String.join("\n", plan);
        assertThat(text).as("%s must not sequentially scan test_result", label)
                .doesNotContain("Seq Scan on test_result");
        assertThat(text).as("%s must not sort test_result rows or spill to disk", label)
                .doesNotContain("Sort Key:")
                .doesNotContain("external");
        assertThat(text).as("%s must use %s", label, expectedRunIndex)
                .matches(Pattern.compile("(?s).*\\b" + Pattern.quote(expectedRunIndex) + "\\b.*"));

        long probes = plan.stream().map(RESULT_PROBES::matcher).filter(Matcher::find)
                .mapToLong(probe -> Long.parseLong(probe.group(1))).sum();
        assertThat(probes).as("%s probes of test_result must be bounded by cases * runs", label)
                .isBetween((long) caseCount, maxResultProbes);

        assertThat(rootSharedBuffers(plan))
                .as("%s shared buffer hits must stay bounded for %d probes", label, maxResultProbes)
                .isLessThanOrEqualTo(maxResultProbes * 10L);
    }

    private static long rootSharedBuffers(List<String> plan) {
        for (String line : plan) {
            Matcher m = BUFFERS.matcher(line);
            if (m.find()) {
                return Long.parseLong(m.group(1)) + (m.group(2) == null ? 0L : Long.parseLong(m.group(2)));
            }
        }
        throw new AssertionError("No root Buffers line found in EXPLAIN output:\n" + String.join("\n", plan));
    }
}
