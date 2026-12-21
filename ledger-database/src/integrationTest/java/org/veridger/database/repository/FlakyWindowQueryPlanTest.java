// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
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
import org.veridger.database.repository.TestRunRepository.Result;
import org.veridger.database.repository.TestRunRepository.Run;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Seed;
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
@DatabaseTest
class FlakyWindowQueryPlanTest {

    private static final Logger LOG = LoggerFactory.getLogger(FlakyWindowQueryPlanTest.class);
    private static final Instant T0 = Instant.parse("2026-12-21T00:00:00Z");
    private static final String SHA = "c".repeat(64);
    private static final Pattern LOOPS = Pattern.compile("loops=(\\d+)\\)");
    private static final Pattern BUFFERS = Pattern.compile("Buffers: shared hit=(\\d+)(?: read=(\\d+))?");

    @Test
    @DisplayName("flakyInWindow uses partial publish_seq DESC indexes and bounded pk_test_result lookups without Seq Scan or Sort across 200 mixed CI and non-CI runs")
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
        ctx.tx(() -> {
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
                        null, null, null, TestCasePriority.P2, ref, hash, hash, "junit5", null, null, null,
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
            return null;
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
        assertBoundedLateralPlan(allPlan, "includeCi=true", "ix_trun_proj_ms_pub", caseCount * window);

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
        assertBoundedLateralPlan(nonCiPlan, "includeCi=false", "ix_trun_proj_ms_pub_nonci", caseCount * window);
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
        ctx.tx(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, msId, "1.0", "boundary");
            long linkedSeq = runs.ensureSummary(pid, msId).publishSeq();
            List<TestCaseRepository.Case> batchCases = new ArrayList<>();
            List<TestCaseRepository.MilestoneLink> batchLinks = new ArrayList<>();
            for (int i = 0; i < allIds.size(); i++) {
                String id = allIds.get(i);
                String ref = "pkg.FlakyBound.t" + (i + 1) + "()";
                String hash = Sha256.ofText(ref).hex();
                batchCases.add(new TestCaseRepository.Case(id, pid, "UNIT", i + 1, i + 1, "Case " + (i + 1),
                        "Purpose " + (i + 1), null, null, null, TestCasePriority.P2, ref, hash, hash, "junit5",
                        null, null, null, TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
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
            return null;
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
        ctx.tx(() -> {
            cases.updateMilestoneLink(pid, c2, msId, false, seqs[4], Seed.ALICE.value(), T0.plusSeconds(10));
            return null;
        });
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
        spec = spec.param(idx++, window);
        spec = spec.param(idx++, project);
        spec = spec.param(idx++, milestone);
        for (String caseId : caseIds) {
            spec = spec.param(idx++, caseId);
        }
        return spec.query(String.class).list();
    }

    private static void assertBoundedLateralPlan(List<String> plan, String label, String expectedRunIndex,
            int maxResultProbes) {
        String text = String.join("\n", plan);
        assertThat(text).as("%s must not sequentially scan test_result", label)
                .doesNotContain("Seq Scan on test_result");
        assertThat(text).as("%s must not sort test_result rows or spill to disk", label)
                .doesNotContain("Sort Key:")
                .doesNotContain("external");
        assertThat(text).as("%s must use %s", label, expectedRunIndex)
                .matches(Pattern.compile("(?s).*\\b" + Pattern.quote(expectedRunIndex) + "\\b.*"));
        assertThat(text).as("%s must probe pk_test_result", label)
                .contains("pk_test_result");

        String pkLine = plan.stream()
                .filter(line -> line.contains("pk_test_result"))
                .findFirst().orElseThrow();
        Matcher loopsMatcher = LOOPS.matcher(pkLine);
        assertThat(loopsMatcher.find()).as("%s pk_test_result loops in: %s", label, pkLine).isTrue();
        int loops = Integer.parseInt(loopsMatcher.group(1));
        assertThat(loops).as("%s pk_test_result probe count must be bounded by cases * window", label)
                .isBetween(1, maxResultProbes);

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
