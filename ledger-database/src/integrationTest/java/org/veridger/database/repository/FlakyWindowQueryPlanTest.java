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
import org.veridger.adapter.junit5.VeridgerCase;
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
    /** What only the statement has that finds the results from the runs, and only the one that reads those of the cases. */
    private static final String FROM_RUNS = "r.run_id = n.id";
    private static final String OWN_RESULTS = "u.id = r.run_id";
    private static final Pattern BUFFERS = Pattern.compile("Buffers: shared hit=(\\d+)(?: read=(\\d+))?");

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9848")
    @Test
    @DisplayName("flakyInWindow uses partial publish_seq DESC indexes and bounded lookups of the results without Seq Scan or Sort across 200 mixed CI and non-CI runs, without statistics of the new rows")
    void flakyInWindowUsesIndexedLateralTopNWithoutSeqScanOrSort() {
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            ctx.txVoid(() -> topNOverMixedRuns(ctx));
        }
    }

    private static void topNOverMixedRuns(LedgerTestContext ctx) {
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

        List<Object> newest = List.of(pid, msId, TestRunRepository.RECENT_RUNS, window, pid, msId);
        // Newest 5 published runs (196..200) are all CI; runs 198, 199, 200 and 197 (odd) are flaky on odd case indices.
        ctx.spy().clear();
        Map<String, Integer> allCounts = runs.flakyInWindow(pid, msId, caseIds, window, true);
        String allSql = ctx.spy().statements().stream()
                .filter(s -> s.contains(FROM_RUNS) && !s.contains("source <> 'CI'"))
                .findFirst().orElseThrow();
        assertThat(allCounts.get(caseIds.get(0))).isZero();
        assertThat(allCounts.get(caseIds.get(1))).isEqualTo(4);

        List<String> allPlan = explainPlan(jdbc, allSql, newest, caseIds);
        String allPlanText = String.join("\n", allPlan);
        LOG.info("EXPLAIN (ANALYZE, BUFFERS) flakyInWindow(includeCi=true):\n{}", allPlanText);
        assertBoundedLateralPlan(allPlan, "includeCi=true", "ix_trun_proj_ms_pub", caseCount, window);

        // Newest 5 published non-CI runs are odd runs 171, 173, 175, 177, 179; runs 175, 177, 179 are flaky on even case indices.
        ctx.spy().clear();
        Map<String, Integer> nonCiCounts = runs.flakyInWindow(pid, msId, caseIds, window, false);
        String nonCiSql = ctx.spy().statements().stream()
                .filter(s -> s.contains(FROM_RUNS) && s.contains("source <> 'CI'"))
                .findFirst().orElseThrow();
        assertThat(nonCiCounts.get(caseIds.get(0))).isEqualTo(3);
        assertThat(nonCiCounts.get(caseIds.get(1))).isZero();

        List<String> nonCiPlan = explainPlan(jdbc, nonCiSql, newest, caseIds);
        String nonCiPlanText = String.join("\n", nonCiPlan);
        LOG.info("EXPLAIN (ANALYZE, BUFFERS) flakyInWindow(includeCi=false):\n{}", nonCiPlanText);
        assertBoundedLateralPlan(nonCiPlan, "includeCi=false", "ix_trun_proj_ms_pub_nonci", caseCount, window);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9849")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9850")
    @Test
    @DisplayName("flakyInWindow does not walk all the runs of a milestone for a case whose long history is in another milestone or in runs that do not count, and reads no history at all while the milestone has only the newest runs")
    void aLongHistoryElsewhereDoesNotWalkTheRuns(LedgerTestContext ctx) {
        Project project = new Seed(ctx).project();
        String pid = project.id().value();
        String code = project.code().value();
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String earlier = "ms-flaky-earlier-" + suffix;
        String msId = "ms-flaky-now-" + suffix;
        TestRunRepository runs = ctx.bean(TestRunRepository.class);
        List<String> ids = seedCases(ctx, project, msId, 3);
        String elsewhere = ids.get(0);
        String mostlyCi = ids.get(1);
        String always = ids.get(2);
        List<String> asked = List.of(elsewhere, mostlyCi);
        int many = TestRunRepository.RECENT_RUNS + 10;
        ctx.txVoid(() -> {
            ctx.bean(MilestoneRepository.class).insert(pid, earlier, "0.9", "the milestone before");
            runs.ensureSummary(pid, earlier);
            for (int no = 1; no <= many; no++) {
                publishRun(runs, pid, earlier, code, no, TestRunSource.LOCAL, List.of(flaky(elsewhere)));
            }
            publishRun(runs, pid, msId, code, many + 1, TestRunSource.LOCAL, List.of(flaky(elsewhere), flaky(mostlyCi)));
        });

        ctx.spy().clear();
        assertThat(runs.flakyInWindow(pid, msId, asked, 5, false)).isEqualTo(Map.of(elsewhere, 1, mostlyCi, 1));
        assertThat(ctx.spy().statements()).as("the newest runs are all there are").noneMatch(s -> s.contains(OWN_RESULTS));

        ctx.txVoid(() -> {
            for (int no = many + 2; no <= 2 * many + 1; no++) {
                publishRun(runs, pid, msId, code, no, TestRunSource.CI, List.of(flaky(mostlyCi)));
            }
            for (int no = 2 * many + 2; no <= 3 * many + 1; no++) {
                publishRun(runs, pid, msId, code, no, TestRunSource.LOCAL, List.of(pass(always)));
            }
        });

        ctx.spy().clear();
        assertThat(runs.flakyInWindow(pid, msId, asked, 5, false)).isEqualTo(Map.of(elsewhere, 1, mostlyCi, 1));
        assertThat(ctx.spy().statements()).as("only the newest runs are looked into").filteredOn(s -> s.contains(FROM_RUNS))
                .hasSize(1);
        assertThat(ctx.spy().statements()).filteredOn(s -> s.contains(OWN_RESULTS)).hasSize(1);
    }

    /** Which cases have a result in which run of the large test, by the number of the run and of the case. */
    private static final int RUNS = 1000;
    private static final int CASES = 2000;
    /** The cases up to this one take part in every run. */
    private static final int LAST_DENSE = 100;
    /** The cases from there up to this one took part in every run up to {@link #LAST_OLD_RUN} and in none since. */
    private static final int LAST_OLD = 150;
    private static final int LAST_OLD_RUN = 900;
    /** Each other case takes part in one run of so many. */
    private static final int SPARSE = 50;

    private static boolean takesPart(int run, int no) {
        return no <= LAST_DENSE || (no <= LAST_OLD ? run <= LAST_OLD_RUN : (run + no) % SPARSE == 0);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9851")
    @Test
    @DisplayName("over 1,000 runs and 2,000 cases of two projects, flakyInWindow looks up each case once in each of the newest runs, reads cases with few results from those and cases with a long history from the runs backwards, reads no result of the other project, and counts right, without statistics of the new rows")
    void flakyInWindowStaysBoundedForCasesThatTakePartInFewRuns() {
        try (LedgerTestContext ctx = LedgerTestContext.createForApplicationAccount()) {
            sparseCasesStayBounded(ctx);
        }
    }

    private static void sparseCasesStayBounded(LedgerTestContext ctx) {
        Seed seed = new Seed(ctx);
        Project other = seed.project();
        ctx.txVoid(() -> seedManyRuns(ctx, other));
        Project project = seed.project();
        ctx.txVoid(() -> {
            List<String> ids = seedManyRuns(ctx, project);
            for (boolean includeCi : new boolean[] {true, false}) {
                assertSparseCases(ctx, project.id().value(), ids, includeCi);
            }
        });
    }

    /** The runs and results of {@link #takesPart} in the milestone {@code ms-<project>}: every second run is of CI. */
    private static List<String> seedManyRuns(LedgerTestContext ctx, Project project) {
        String pid = project.id().value();
        JdbcClient jdbc = ctx.bean(JdbcClient.class);
        List<String> ids = seedCases(ctx, project, "ms-" + pid, CASES);
        jdbc.sql("INSERT INTO test_run (id, project_id, milestone_id, run_no, run_key, params_sha256, source, "
                + "expected_shards, state, publish_seq, pass_count, fail_count, error_count, skip_count, flaky_count, "
                + "created_by, created_at, published_at, version) SELECT :project || '-many-' || r, :project, :milestone, r, "
                + "'many-' || r, :sha, CASE WHEN MOD(r, 2) = 0 THEN 'CI' ELSE 'LOCAL' END, 1, 'PUBLISHED', r, 0, 0, 0, 0, 0, "
                + ":author, CAST(:at AS TIMESTAMP), CAST(:at AS TIMESTAMP), 1 FROM generate_series(1, :runs) AS r")
                .param("project", pid).param("milestone", "ms-" + pid).param("sha", SHA).param("author", Seed.ALICE.value())
                .param("at", UtcTime.toDb(T0)).param("runs", RUNS).update();
        jdbc.sql("INSERT INTO test_result (run_id, case_id, shard_no, outcome, flaky_flag, attempts) "
                + "SELECT :project || '-many-' || r, tc.id, 1, 'PASS', CASE WHEN MOD(r + tc.case_no, 3) = 0 THEN 1 ELSE 0 END, 1 "
                + "FROM test_case tc CROSS JOIN generate_series(1, :runs) AS r WHERE tc.project_id = :project "
                + "AND (tc.case_no <= :dense OR (tc.case_no > :dense AND tc.case_no <= :old AND r <= :oldRun) "
                + "OR (tc.case_no > :old AND MOD(r + tc.case_no, :sparse) = 0))")
                .param("project", pid).param("runs", RUNS).param("dense", LAST_DENSE).param("old", LAST_OLD)
                .param("oldRun", LAST_OLD_RUN).param("sparse", SPARSE).update();
        // the milestone published them all
        ctx.bean(TestRunRepository.class).putSummary(new TestRunRepository.Summary(pid, "ms-" + pid, 0, 0, 0, 0, 0, RUNS, 0));
        return ids;
    }

    private static Map<String, Integer> expectedFlaky(List<String> ids, int window, boolean includeCi) {
        Map<String, Integer> expected = new HashMap<>();
        for (int no = 1; no <= ids.size(); no++) {
            int found = 0;
            int flaky = 0;
            for (int r = RUNS; r >= 1 && found < window; r--) {
                if ((includeCi || r % 2 == 1) && takesPart(r, no)) {
                    found++;
                    flaky += (r + no) % 3 == 0 ? 1 : 0;
                }
            }
            if (found > 0) {
                expected.put(ids.get(no - 1), flaky);
            }
        }
        return expected;
    }

    private static void assertSparseCases(LedgerTestContext ctx, String pid, List<String> ids, boolean includeCi) {
        int window = 20;
        int recent = TestRunRepository.RECENT_RUNS;
        int old = LAST_OLD - LAST_DENSE;
        int sparse = CASES - LAST_OLD;
        String msId = "ms-" + pid;
        JdbcClient jdbc = ctx.bean(JdbcClient.class);
        Map<String, Integer> expected = expectedFlaky(ids, window, includeCi);
        ctx.spy().clear();
        long resultsBefore = rowsRead(jdbc, "test_result");
        long runsBefore = rowsRead(jdbc, "test_run");

        assertThat(ctx.bean(TestRunRepository.class).flakyInWindow(pid, msId, ids, window, includeCi)).isEqualTo(expected);

        long results = rowsRead(jdbc, "test_result") - resultsBefore;
        long runs = rowsRead(jdbc, "test_run") - runsBefore;
        List<String> statements = List.copyOf(ctx.spy().statements());
        List<String> fromRuns = statements.stream().filter(s -> s.contains(FROM_RUNS)).toList();
        List<String> ownResults = statements.stream().filter(s -> s.contains(OWN_RESULTS)).toList();
        // the newest runs once a chunk, then the runs backwards for the cases with a long history, which are all in the first chunk
        assertThat(fromRuns).hasSize(CASES / InLists.CHUNK_SIZE + 1);
        // each of them binds the number of results, the project and the milestone besides the ids
        assertThat(ownResults.stream().mapToLong(s -> s.chars().filter(c -> c == '?').count() - 3).sum())
                .as("only the cases without a full window are read from their own results").isEqualTo(old + sparse);
        // an old case reads one counted result more than the limit, and without the runs of CI each second one does not count
        int ownOfOld = (includeCi ? 1 : 2) * (recent + 1);
        // a dense case fills its window; an old one reads its own results and then its window; a sparse one has a result in at
        // most two of the newest runs and then all its own
        assertThat(results).as("rows of test_result read, includeCi=%s", includeCi).isLessThanOrEqualTo(
                (long) LAST_DENSE * window + (long) old * (ownOfOld + window) + (long) sparse * (2 + RUNS / SPARSE));
        // the newest runs of each case, the run of each own result, and the runs back to the last ones of the old cases
        int walked = RUNS - LAST_OLD_RUN + window;
        assertThat(runs).as("rows of test_run read, includeCi=%s", includeCi).isLessThanOrEqualTo(
                (long) CASES * recent + (long) old * ownOfOld + (long) sparse * RUNS / SPARSE + (long) old * walked);

        String runIndex = includeCi ? "ix_trun_proj_ms_pub" : "ix_trun_proj_ms_pub_nonci";
        String label = "includeCi=" + includeCi;
        assertBoundedLateralPlan(explainPlan(jdbc, fromRuns.getFirst(), List.of(pid, msId, recent, window, pid, msId),
                ids.subList(0, InLists.CHUNK_SIZE)), "newest runs, " + label, runIndex, InLists.CHUNK_SIZE, recent);
        assertBoundedLateralPlan(explainPlan(jdbc, fromRuns.get(1), List.of(pid, msId, Integer.MAX_VALUE, window, pid, msId),
                ids.subList(LAST_DENSE, LAST_OLD)), "runs backwards, " + label, runIndex, old, walked);

        List<String> ownPlan = explainPlan(jdbc, ownResults.getFirst(), List.of(recent + 1, pid, msId),
                ids.subList(LAST_DENSE, InLists.CHUNK_SIZE));
        LOG.info("EXPLAIN (ANALYZE, BUFFERS) own results, {}:\n{}", label, String.join("\n", ownPlan));
        assertThat(String.join("\n", ownPlan)).as("own results, %s", label).contains("ix_tres_case", "pk_test_run")
                .doesNotContain("Seq Scan on test_result", "Seq Scan on test_run", "Sort Key:");
        long ownRows = (long) old * ownOfOld + (long) (InLists.CHUNK_SIZE - LAST_OLD) * RUNS / SPARSE;
        assertThat(rootSharedBuffers(ownPlan)).as("shared buffers for %d own results, %s", ownRows, label)
                .isLessThanOrEqualTo(ownRows * 10L);
    }

    /** The rows of the table that the current transaction has read, by an index or in the order of the table. */
    private static long rowsRead(JdbcClient jdbc, String table) {
        return jdbc.sql("SELECT COALESCE(idx_tup_fetch, 0) + seq_tup_read FROM pg_stat_xact_user_tables WHERE relname = ?")
                .param(table).query(Long.class).single();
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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9852")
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

    /** The plan of {@code sql} with its parameters: the {@code leading} ones, then the ids of the cases. */
    private static List<String> explainPlan(JdbcClient jdbc, String sql, List<Object> leading, List<String> caseIds) {
        return jdbc.sql("EXPLAIN (ANALYZE, BUFFERS) " + sql).params(leading).params(caseIds)
                .query((rs, _) -> rs.getString(1)).list();
    }

    /** The plan looks up the results by an index, for each case once in each of at most {@code runsPerCase} runs. */
    private static void assertBoundedLateralPlan(List<String> plan, String label, String expectedRunIndex,
            int caseCount, int runsPerCase) {
        long maxResultProbes = (long) caseCount * runsPerCase;
        String text = String.join("\n", plan);
        assertThat(text).as("%s must not sequentially scan the results or the runs", label)
                .doesNotContain("Seq Scan on test_result", "Seq Scan on test_run");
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
