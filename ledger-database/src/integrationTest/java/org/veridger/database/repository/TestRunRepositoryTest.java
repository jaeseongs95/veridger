// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.database.repository.TestRunRepository.CaseResult;
import org.veridger.database.repository.TestRunRepository.Result;
import org.veridger.database.repository.TestRunRepository.ResultGroup;
import org.veridger.database.repository.TestRunRepository.Run;
import org.veridger.database.repository.TestRunRepository.StateCount;
import org.veridger.database.support.DatabaseTest;
import org.veridger.database.support.LedgerTestContext;
import org.veridger.database.support.Parallel;
import org.veridger.database.support.Seed;
import org.veridger.database.support.StoredResults;
import org.veridger.domain.model.Project;
import org.veridger.domain.rule.TestCasePriority;
import org.veridger.domain.rule.TestCaseResult;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestResultPart;
import org.veridger.domain.rule.TestRunSource;
import org.veridger.domain.rule.TestRunState;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.Waits;

/**
 * The test runs of a milestone, their shards and results, the latest state of each case and the summary of the milestone, as they
 * are listed and paged.
 */
@VeridgerKind("INT")
@DatabaseTest
class TestRunRepositoryTest {

    private static final Instant T0 = Instant.parse("2026-12-10T09:00:00.750000Z");
    private static final String SHA = "b".repeat(64);

    private LedgerTestContext ctx;
    private TestRunRepository runs;
    private String project;
    private String code;
    private String milestone;
    private String later;
    private List<String> cases;

    @BeforeEach
    void setUp(LedgerTestContext context) {
        ctx = context;
        runs = ctx.bean(TestRunRepository.class);
        Project created = new Seed(ctx).project();
        project = created.id().value();
        code = created.code().value();
        milestone = project + "|1.0";
        later = project + "|2.0";
        ctx.txVoid(() -> {
            MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
            milestones.insert(project, milestone, "1.0", "first");
            milestones.insert(project, later, "2.0", "second");
        });
        cases = List.of(code + "-TC-UNIT-0001", code + "-TC-UNIT-0002", code + "-TC-UNIT-0003");
        String[] titles = {"login works", "logout 100% clean", "search finds"};
        List<TestCaseRepository.Case> rows = new ArrayList<>();
        for (int n = 0; n < cases.size(); n++) {
            String ref = "pkg.Suite.case" + (n + 1) + "()";
            String hash = Sha256.ofText(ref).hex();
            rows.add(new TestCaseRepository.Case(cases.get(n), project, "UNIT", n + 1, n + 1, titles[n], null, "purpose " + (n + 1), null,
                    null,
                    null, null, null, null, TestCasePriority.P2, ref, hash, hash, "junit5", "src/Suite.java", null, TestCaseState.ACTIVE, 0,
                    Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
        }
        ctx.txVoid(() -> {
            TestCaseRepository catalog = ctx.bean(TestCaseRepository.class);
            catalog.insertCases(rows);
            for (String each : List.of(milestone, later)) {
                long seq = runs.ensureSummary(project, each).publishSeq();
                catalog.linkCases(cases.stream().map(id -> new TestCaseRepository.MilestoneLink(project, id, each, false, seq,
                        Seed.ALICE.value(), T0)).toList());
            }
        });
    }

    private Run run(long no, String milestoneId, TestRunSource source, TestRunState state) {
        Run run = new Run(code + "-TR-" + String.format(Locale.ROOT, "%04d", no), project, milestoneId, no, "rk-" + no, SHA, "linux",
                source, null, null, null, 1, state, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0.plusSeconds(no), null, 0);
        ctx.txVoid(() -> runs.insertRun(run));
        return run;
    }

    private Run published(long no, String milestoneId, List<Result> results) {
        Run run = run(no, milestoneId, TestRunSource.LOCAL, TestRunState.OPEN);
        ctx.txVoid(() -> {
            StoredResults.insert(ctx, run.id(), results);
            long seq = runs.nextPublishSeq(runs.summary(project, milestoneId).orElseThrow());
            runs.publish(run, seq, 0, 0, 0, 0, 0, T0.plusSeconds(100 + no));
            runs.applyRun(project, milestoneId, run, seq, T0.plusSeconds(100 + no));
        });
        return run;
    }

    private Result result(int caseIndex, TestOutcome outcome) {
        return new Result(cases.get(caseIndex), 1, outcome, false, 1, 10L, outcome == TestOutcome.PASS ? null : "it broke");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10663")
    @Test
    @DisplayName("the runs of a commit are found by the leading digits of the commit alone: a percent sign or an underscore in the "
            + "text is no wildcard")
    void aCommitPrefixIsNoPattern() {
        Run run = new Run(code + "-TR-0001", project, milestone, 1, "rk-commit", SHA, "linux", TestRunSource.CI, null, null,
                "abcdef1234567", 1, TestRunState.OPEN, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0, null, 0);
        ctx.txVoid(() -> {
            runs.insertRun(run);
            runs.publish(run, runs.nextPublishSeq(runs.summary(project, milestone).orElseThrow()), 0, 0, 0, 0, 0, T0.plusSeconds(1));
        });

        assertThat(runs.publishedRunsOfCommit(project, "abcdef1", 10)).extracting(Run::runNo).containsExactly(1L);
        assertThat(runs.publishedRunsOfCommit(project, "%", 10)).isEmpty();
        assertThat(runs.publishedRunsOfCommit(project, "abcde_1", 10)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7470")
    @Test
    @DisplayName("a run is found by its key; a page of runs is the newest first, before a run number, filtered by milestone, state and "
            + "source")
    void runsArePaged() {
        Run first = run(1, milestone, TestRunSource.LOCAL, TestRunState.OPEN);
        run(2, milestone, TestRunSource.CI, TestRunState.SEALED);
        run(3, later, TestRunSource.CI, TestRunState.OPEN);
        run(4, milestone, TestRunSource.OAUTH, TestRunState.OPEN);

        assertThat(runs.runByKey(project, "rk-1")).contains(first);
        assertThat(runs.runByKey(project, "rk-9")).isEmpty();
        assertThat(runs.runPage(project, milestone, Long.MAX_VALUE, 10)).extracting(Run::runNo).containsExactly(4L, 2L, 1L);
        assertThat(runs.runPage(project, milestone, 4, 1)).extracting(Run::runNo).containsExactly(2L);
        assertThat(runs.runPage(project, milestone, List.of(TestRunState.OPEN), List.of(), Long.MAX_VALUE, 10)).extracting(Run::runNo)
                .containsExactly(4L, 1L);
        assertThat(runs.runPage(project, milestone, List.of(), List.of(TestRunSource.CI), Long.MAX_VALUE, 10)).extracting(Run::runNo)
                .containsExactly(2L);
        assertThat(runs.runCount(project, milestone, List.of(), List.of())).isEqualTo(3);
        assertThat(runs.runCount(project, milestone, List.of(TestRunState.OPEN), List.of(TestRunSource.LOCAL))).isEqualTo(1);
        assertThat(runs.runPage(project, milestone, List.of(TestRunState.OPEN), List.of(TestRunSource.LOCAL), Long.MAX_VALUE, 10))
                .extracting(Run::runNo)
                .containsExactly(1L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7471")
    @Test
    @DisplayName("the shards of a run are recorded once each and listed in their order with their hash and row count")
    void shardsOfARun() {
        Run run = run(1, milestone, TestRunSource.CI, TestRunState.OPEN);
        ctx.spy().clear();
        ctx.txVoid(() -> {
            assertThat(runs.insertShard(run.id(), 2, "c".repeat(64), 5, "ci:1", T0)).isTrue();
            assertThat(runs.insertShard(run.id(), 1, SHA, 3, "ci:1", T0)).isTrue();
            assertThat(runs.insertShard(run.id(), 1, SHA, 3, "ci:1", T0)).isFalse();
        });
        assertThat(ctx.spy().statements()).as("one insert that skips a taken key per shard, no read of the key before it")
                .filteredOn(sql -> sql.contains("test_run_shard")).hasSize(3)
                .allSatisfy(sql -> assertThat(sql).startsWith("INSERT INTO test_run_shard").contains("ON CONFLICT"));

        assertThat(runs.shardsOf(run.id())).containsExactly(new TestRunRepository.Shard(1, SHA, 3),
                new TestRunRepository.Shard(2, "c".repeat(64), 5));
        assertThat(runs.shards(run.id())).isEqualTo(2);
        assertThat(runs.shardsOf("none")).isEmpty();
    }

    private static TestResultPart part(@Nullable String variant, @Nullable String name, TestOutcome outcome) {
        return new TestResultPart(variant, name, outcome, false, 5L, outcome == TestOutcome.PASS ? null : name + " broke");
    }

    private static TestRunRepository.Shard shard(int number) {
        return new TestRunRepository.Shard(number, SHA, 1);
    }

    private boolean addShard(Run run, int number, CaseResult... results) {
        return ctx.tx(() -> runs.addShard(run.id(), shard(number), List.of(results), "ci:1", T0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9983")
    @Test
    @DisplayName("a second file of a run is merged into its results: the graver outcome decides, the parts are joined and counted, "
            + "and a case of the first file alone stays")
    void aSecondFileIsMerged() {
        Run run = run(1, milestone, TestRunSource.CI, TestRunState.OPEN);
        TestCaseResult linux = new TestCaseResult(TestOutcome.PASS, false, 1, 10L, null, 2,
                List.of(part("linux", "[1]", TestOutcome.PASS), part("linux", "[2]", TestOutcome.PASS)));
        TestCaseResult windows = new TestCaseResult(TestOutcome.FAIL, false, 1, 20L, "[2] broke", 2,
                List.of(part("windows", "[1]", TestOutcome.PASS), part("windows", "[2]", TestOutcome.FAIL)));
        TestCaseResult plain = TestCaseResult.single(null, TestOutcome.PASS, true, 2, null, null);

        assertThat(addShard(run, 2, new CaseResult(cases.get(0), linux), new CaseResult(cases.get(1), plain))).isTrue();
        assertThat(addShard(run, 1, new CaseResult(cases.get(0), windows), new CaseResult(cases.get(2), linux))).isTrue();

        assertThat(runs.resultsAmong(run.id(), cases)).containsOnly(Map.entry(cases.get(0), linux.mergedWith(windows)),
                Map.entry(cases.get(1), plain), Map.entry(cases.get(2), linux));
        assertThat(runs.resultPage(run.id(), "", false, 10)).containsExactly(
                new Result(cases.get(0), 1, TestOutcome.FAIL, false, 2, 30L, "[2] broke"),
                new Result(cases.get(1), 2, TestOutcome.PASS, true, 2, null, null),
                new Result(cases.get(2), 1, TestOutcome.PASS, false, 1, 10L, null));
        assertThat(ctx.jdbc().sql("SELECT COUNT(*) FROM test_result_part WHERE run_id = :run AND case_id = :case")
                .param("run", run.id()).param("case", cases.get(1)).query(Long.class).single())
                .as("a method that gave one result needs no part").isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9984")
    @Test
    @DisplayName("a file that is sent again is not merged again, and the same part in two files counts once")
    void aResentFileIsNotMerged() {
        Run run = run(1, milestone, TestRunSource.CI, TestRunState.OPEN);
        TestCaseResult result = new TestCaseResult(TestOutcome.PASS, false, 1, 10L, null, 1, List.of(part(null, "[1]", TestOutcome.PASS)));
        CaseResult sent = new CaseResult(cases.getFirst(), result);

        assertThat(addShard(run, 1, sent)).isTrue();
        assertThat(addShard(run, 1, sent)).isFalse();
        assertThat(runs.resultsAmong(run.id(), cases)).containsOnly(Map.entry(cases.getFirst(), result));

        assertThat(addShard(run, 2, sent)).isTrue();
        assertThat(runs.resultsAmong(run.id(), cases).get(cases.getFirst()).partCount()).isEqualTo(1);
        assertThat(runs.shards(run.id())).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9985")
    @Test
    @DisplayName("a merged result keeps the parts of each file, the gravest first, and a result of an earlier release is merged as one "
            + "part")
    void theGravestPartsAreStored() {
        Run run = run(1, milestone, TestRunSource.CI, TestRunState.OPEN);
        ctx.txVoid(() -> StoredResults.insert(ctx, run.id(), List.of(result(0, TestOutcome.SKIP))));
        List<TestResultPart> passed = IntStream.range(0, 190).mapToObj(n -> part("linux", "[" + n + "]", TestOutcome.PASS)).toList();
        List<TestResultPart> failed = IntStream.range(0, 30).mapToObj(n -> part("windows", "[" + n + "]", TestOutcome.FAIL)).toList();

        addShard(run, 2, new CaseResult(cases.getFirst(), new TestCaseResult(TestOutcome.PASS, false, 1, null, null, 190, passed)));
        addShard(run, 3, new CaseResult(cases.getFirst(), new TestCaseResult(TestOutcome.FAIL, false, 1, null, null, 30, failed)));

        TestCaseResult stored = runs.resultsAmong(run.id(), cases).get(cases.getFirst());
        assertThat(stored.outcome()).isEqualTo(TestOutcome.FAIL);
        assertThat(stored.partCount()).isEqualTo(221);
        assertThat(stored.parts()).hasSize(221).startsWith(failed.getFirst());
        assertThat(stored.parts()).filteredOn(part -> part.outcome() == TestOutcome.FAIL).hasSize(30);
        assertThat(stored.parts()).extracting(TestResultPart::outcome).as("the skipped one is the last").endsWith(TestOutcome.SKIP);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9986")
    @Test
    @DisplayName("a run that is no longer open takes no file, and nothing of the file is stored")
    void aSealedRunTakesNoFile() {
        Run run = run(1, milestone, TestRunSource.CI, TestRunState.SEALED);
        CaseResult sent = new CaseResult(cases.getFirst(), TestCaseResult.single(null, TestOutcome.PASS, false, 1, null, null));

        assertThatIllegalStateException().isThrownBy(() -> addShard(run, 1, sent));

        assertThat(runs.shards(run.id())).isZero();
        assertThat(runs.resultsAmong(run.id(), cases)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9987")
    @Test
    @DisplayName("a file of a run that arrives while another one is being added waits for it and is then merged with its results")
    void aFileWaitsForTheOneBeingAdded() throws Exception {
        Run run = run(1, milestone, TestRunSource.CI, TestRunState.OPEN);
        TestCaseResult linux = new TestCaseResult(TestOutcome.PASS, false, 1, 1L, null, 1, List.of(part("linux", "[1]", TestOutcome.PASS)));
        TestCaseResult windows = new TestCaseResult(TestOutcome.FAIL, false, 1, 2L, "[1] broke", 1,
                List.of(part("windows", "[1]", TestOutcome.FAIL)));

        Future<Boolean> second = ctx.tx(() -> {
            assertThat(addShard(run, 1, new CaseResult(cases.getFirst(), linux))).isTrue();
            return Parallel.startBehind(ctx.jdbc(),
                    () -> addShard(run, 2, new CaseResult(cases.getFirst(), windows)));
        });

        assertThat(second.get(Waits.STUCK.toSeconds(), TimeUnit.SECONDS)).isTrue();
        assertThat(runs.resultsAmong(run.id(), cases)).containsOnly(Map.entry(cases.getFirst(), linux.mergedWith(windows)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7472")
    @Test
    @DisplayName("a page of results is in case order after a case, filtered to the unmet ones, to one outcome, or to a text in the id, "
            + "title or purpose of the case, the text taken literally")
    void resultsArePaged() {
        Run run = run(1, milestone, TestRunSource.LOCAL, TestRunState.OPEN);
        ctx.txVoid(() -> StoredResults.insert(ctx, run.id(),
                List.of(result(2, TestOutcome.SKIP), result(0, TestOutcome.PASS), result(1, TestOutcome.FAIL))));

        assertThat(runs.resultPage(run.id(), "", false, 10)).extracting(Result::caseId).containsExactlyElementsOf(cases);
        assertThat(runs.resultPage(run.id(), cases.get(0), false, 1)).extracting(Result::caseId).containsExactly(cases.get(1));
        assertThat(runs.resultPage(run.id(), "", true, 10)).extracting(Result::caseId).containsExactly(cases.get(1), cases.get(2));
        assertThat(matching(run, false, List.of(TestOutcome.SKIP), null)).containsExactly(cases.get(2));
        assertThat(matching(run, false, List.of(), "LOGIN")).as("title, any case").containsExactly(cases.get(0));
        assertThat(matching(run, false, List.of(), "100%")).as("a literal percent sign").containsExactly(cases.get(1));
        assertThat(matching(run, false, List.of(), "n%s")).as("a percent sign is no wildcard").isEmpty();
        assertThat(matching(run, false, List.of(), "UNIT-0003")).as("number of the case").containsExactly(cases.get(2));
        assertThat(matching(run, false, List.of(), "purpose 2")).containsExactly(cases.get(1));
        assertThat(matching(run, true, List.of(TestOutcome.FAIL), "UNIT-0002")).containsExactly(cases.get(1));
    }

    private List<String> matching(Run run, boolean unmetOnly, List<TestOutcome> outcomes, @Nullable String containsText) {
        return runs.gravestResultPage(run.id(), ResultGroup.ERROR, "", unmetOnly, outcomes, containsText, 10).stream()
                .map(Result::caseId).toList();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10815")
    @Test
    @DisplayName("the gravest results of a run come first, a pass on a retry before the other passes, each group in case order, and a "
            + "page goes on after a case of its group into the next groups")
    void resultsArePagedTheGravestFirst() {
        Run run = run(1, milestone, TestRunSource.LOCAL, TestRunState.OPEN);
        Result passed = result(0, TestOutcome.PASS);
        Result retried = new Result(cases.get(1), 1, TestOutcome.PASS, true, 2, 10L, null);
        Result errored = result(2, TestOutcome.ERROR);
        ctx.txVoid(() -> StoredResults.insert(ctx, run.id(), List.of(passed, retried, errored)));

        assertThat(runs.gravestResultPage(run.id(), ResultGroup.ERROR, "", false, List.of(), null, 10))
                .containsExactly(errored, retried, passed);
        assertThat(runs.gravestResultPage(run.id(), ResultGroup.ERROR, cases.get(2), false, List.of(), null, 1))
                .containsExactly(retried);
        assertThat(runs.gravestResultPage(run.id(), ResultGroup.FLAKY, cases.get(1), false, List.of(), null, 10))
                .containsExactly(passed);
        assertThat(runs.gravestResultPage(run.id(), ResultGroup.ERROR, "", false, List.of(TestOutcome.PASS), null, 10))
                .containsExactly(retried, passed);
        assertThat(runs.gravestResultPage(run.id(), ResultGroup.ERROR, "", true, List.of(), null, 10)).containsExactly(errored);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10816")
    @Test
    @DisplayName("results of one group are in case order, and a page starts after the case it is given")
    void resultsOfOneGroupArePagedInCaseOrder() {
        Run run = run(1, milestone, TestRunSource.LOCAL, TestRunState.OPEN);
        ctx.txVoid(() -> StoredResults.insert(ctx, run.id(),
                List.of(result(2, TestOutcome.FAIL), result(0, TestOutcome.FAIL), result(1, TestOutcome.SKIP))));

        assertThat(runs.gravestResultPage(run.id(), ResultGroup.FAIL, cases.get(0), false, List.of(), null, 10))
                .extracting(Result::caseId).containsExactly(cases.get(2), cases.get(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10817")
    @Test
    @DisplayName("the last result of a case up to a time is that of the newest run with one; a case that the newest runs skipped or "
            + "did not hold has it from an older run, and one without a result is left out")
    void theLastResultsComeFromOlderRunsToo() {
        Run oldest = published(1, milestone, List.of(result(0, TestOutcome.FAIL), result(1, TestOutcome.PASS)));
        published(2, later, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.SKIP)));
        published(3, milestone, List.of(result(0, TestOutcome.PASS)));
        Run newest = published(4, milestone, List.of(result(0, TestOutcome.ERROR)));
        published(5, milestone, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.FAIL)));

        Map<String, Map.Entry<Run, Result>> last = runs.lastResultsUpTo(project, cases, T0.plusSeconds(104));

        assertThat(last).containsOnlyKeys(cases.get(0), cases.get(1));
        assertThat(last.get(cases.get(0))).satisfies(entry -> {
            assertThat(entry.getKey().id()).isEqualTo(newest.id());
            assertThat(entry.getValue().outcome()).isEqualTo(TestOutcome.ERROR);
        });
        assertThat(last.get(cases.get(1))).satisfies(entry -> {
            assertThat(entry.getKey().id()).isEqualTo(oldest.id());
            assertThat(entry.getValue().outcome()).isEqualTo(TestOutcome.PASS);
        });
        assertThat(runs.lastResultsUpTo(project, cases, T0)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB10")
    @Test
    @DisplayName("where the project has fewer runs than are looked through first, the last results are not asked for a second time")
    void fewRunsAreReadOnce() {
        published(1, milestone, List.of(result(0, TestOutcome.PASS)));
        published(2, milestone, List.of(result(1, TestOutcome.PASS)));
        ctx.spy().clear();

        assertThat(runs.lastResultsUpTo(project, cases, T0.plusSeconds(200))).containsOnlyKeys(cases.get(0), cases.get(1));
        assertThat(ctx.spy().statements()).as("the newest runs, then their results").hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7473")
    @Test
    @DisplayName("the published results of a case across the milestones of a project are the newest run first, before a run number; "
            + "an unpublished run is not among them")
    void theResultsOfACaseAcrossMilestones() {
        Run first = published(1, milestone, List.of(result(0, TestOutcome.FAIL)));
        Run second = published(2, later, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.PASS)));
        Run open = run(3, milestone, TestRunSource.LOCAL, TestRunState.OPEN);
        ctx.txVoid(() -> StoredResults.insert(ctx, open.id(), List.of(result(0, TestOutcome.ERROR))));

        List<Map.Entry<Run, Result>> page = runs.caseResultsPage(project, cases.getFirst(), Long.MAX_VALUE, 10);
        assertThat(page).extracting(entry -> entry.getKey().id()).containsExactly(second.id(), first.id());
        assertThat(page).extracting(entry -> entry.getValue().outcome()).containsExactly(TestOutcome.PASS, TestOutcome.FAIL);
        assertThat(page.getFirst().getKey().state()).isEqualTo(TestRunState.PUBLISHED);
        assertThat(runs.caseResultsPage(project, cases.get(0), 2, 10)).extracting(entry -> entry.getKey().id())
                .containsExactly(first.id());
        assertThat(runs.caseResultsPage(project, cases.get(0), Long.MAX_VALUE, 1)).hasSize(1);
        assertThat(runs.caseResultsPage(project, cases.get(2), Long.MAX_VALUE, 10)).isEmpty();
    }

    /** Every column of the state of a case in the milestone, in the order of the table; none when it has no state. */
    private List<Map<String, @Nullable Object>> stateOf(String caseId) {
        return ctx.jdbc().sql("SELECT outcome, flaky_flag, last_run_id, publish_seq, result_at, non_ci_outcome, "
                + "non_ci_flaky_flag, non_ci_run_id, non_ci_publish_seq, non_ci_result_at FROM test_case_state "
                + "WHERE project_id = :project AND milestone_id = :milestone AND case_id = :case")
                .param("project", project).param("milestone", milestone).param("case", caseId).query().listOfRows();
    }

    private Run applied(long no, TestRunSource source, long publishSeq, List<Result> results) {
        Run run = run(no, milestone, source, TestRunState.OPEN);
        ctx.txVoid(() -> {
            StoredResults.insert(ctx, run.id(), results);
            runs.applyRun(project, milestone, run, publishSeq, T0.plusSeconds(publishSeq));
        });
        return run;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9988")
    @ParameterizedTest
    @EnumSource(value = TestRunSource.class, names = {"LOCAL", "CI"})
    @DisplayName("a run replaces the states of its own cases and adds the missing ones; a result published before the state of a case, or "
            + "together with it, does not replace it")
    void anOlderResultDoesNotReplaceANewerOne(TestRunSource source) {
        applied(1, source, 3, List.of(result(0, TestOutcome.PASS)));
        List<Map<String, @Nullable Object>> newest = stateOf(cases.getFirst());

        applied(2, source, 2, List.of(result(0, TestOutcome.FAIL), result(1, TestOutcome.FAIL)));
        applied(3, source, 3, List.of(result(0, TestOutcome.ERROR)));

        assertThat(stateOf(cases.getFirst())).isEqualTo(newest);
        assertThat(stateOf(cases.get(1))).singleElement().satisfies(state -> assertThat(state)
                .containsEntry("outcome", "FAIL").containsEntry("publish_seq", 2L));
        assertThat(stateOf(cases.get(2))).isEmpty();

        Run later = applied(4, source, 4, List.of(new Result(cases.getFirst(), 1, TestOutcome.PASS, true, 2, 10L, null)));
        assertThat(stateOf(cases.getFirst())).singleElement().satisfies(state -> assertThat(state)
                .containsEntry("outcome", "PASS").containsEntry("flaky_flag", 1).containsEntry("last_run_id", later.id())
                .containsEntry("publish_seq", 4L));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9989")
    @ParameterizedTest
    @EnumSource(value = TestRunSource.class, names = {"LOCAL", "CI"})
    @DisplayName("a case that is no longer linked to the milestone gets no state from a run that has a result of it, and one that is left "
            + "over stays as it is")
    void anUnlinkedCaseGetsNoState(TestRunSource source) {
        applied(1, source, 1, List.of(result(1, TestOutcome.PASS)));
        List<Map<String, @Nullable Object>> leftOver = stateOf(cases.get(1));
        ctx.txVoid(() -> {
            ctx.bean(TestCaseRepository.class).unlinkCases(project, milestone, List.of(cases.get(0)));
            ctx.bean(TestCaseRepository.class).unlinkCases(project, milestone, List.of(cases.get(1)));
        });

        applied(2, source, 2, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.FAIL), result(2, TestOutcome.PASS)));

        assertThat(stateOf(cases.get(0))).as("linked to the other milestone only").isEmpty();
        assertThat(stateOf(cases.get(1))).isEqualTo(leftOver);
        assertThat(stateOf(cases.get(2))).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10448")
    @Test
    @DisplayName("a run with more results than one list of ids holds gives every case its state and replaces every state that "
            + "is older, and the counts of the milestone take each of them")
    void aRunLargerThanOneListOfIds() {
        List<String> many = IntStream.rangeClosed(1, 1201).mapToObj(n -> code + "-TC-UNIT-" + (1000 + n)).toList();
        ctx.txVoid(() -> {
            TestCaseRepository catalog = ctx.bean(TestCaseRepository.class);
            catalog.insertCases(IntStream.range(0, many.size()).mapToObj(n -> new TestCaseRepository.Case(many.get(n), project, "UNIT",
                    1001 + n, 1001 + n, "many", null, "purpose", null, null, null, null, null, null, TestCasePriority.P2, null, null,
                    many.get(n), null, null, null, TestCaseState.ACTIVE, 0, Seed.ALICE.value(), T0, Seed.ALICE.value(), T0)).toList());
            catalog.linkCases(many.stream().map(id -> new TestCaseRepository.MilestoneLink(project, id, milestone, false, 0,
                    Seed.ALICE.value(), T0)).toList());
        });

        applied(1, TestRunSource.LOCAL, 1, many.stream().map(id -> new Result(id, 1, TestOutcome.FAIL, false, 1, 10L, null))
                .toList());
        assertThat(runs.stateCounts(project, milestone, true)).containsExactlyInAnyOrder(
                new StateCount(TestOutcome.FAIL, false, null, many.size()), new StateCount(null, false, null, cases.size()));

        Run second = applied(2, TestRunSource.LOCAL, 2, many.stream()
                .map(id -> new Result(id, 1, TestOutcome.PASS, false, 1, 10L, null)).toList());
        assertThat(runs.countedStates(project, milestone).values()).hasSize(many.size()).allSatisfy(state -> {
            assertThat(state.outcome()).isEqualTo(TestOutcome.PASS);
            assertThat(state.lastRunId()).isEqualTo(second.id());
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10470")
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("the cases of a milestone are counted by one join of their states, not by a lookup of the state of each case")
    void theCountIsOneJoin(boolean includeCi) {
        applied(1, TestRunSource.LOCAL, 1, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.FAIL)));
        ctx.spy().clear();

        assertThat(runs.stateCounts(project, milestone, includeCi)).containsExactlyInAnyOrder(
                new StateCount(TestOutcome.PASS, false, null, 1), new StateCount(TestOutcome.FAIL, false, null, 1),
                new StateCount(null, false, null, 1));
        assertThat(ctx.spy().statements()).filteredOn(sql -> sql.contains("test_case_state")).singleElement()
                .satisfies(sql -> assertThat(sql).contains("LEFT JOIN test_case_state s ON").doesNotContain("LATERAL"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9990")
    @Test
    @DisplayName("a run of CI moves the latest result of a case and leaves its latest result outside CI; a run outside CI moves both")
    void aCiRunLeavesTheResultOutsideCi() {
        Run local = applied(1, TestRunSource.LOCAL, 1, List.of(result(0, TestOutcome.PASS)));
        Map<String, @Nullable Object> before = stateOf(cases.getFirst()).getFirst();

        Run ci = applied(2, TestRunSource.CI, 2, List.of(result(0, TestOutcome.FAIL), result(1, TestOutcome.FAIL)));

        Map<String, @Nullable Object> after = stateOf(cases.getFirst()).getFirst();
        assertThat(after).containsEntry("outcome", "FAIL").containsEntry("last_run_id", ci.id()).containsEntry("publish_seq", 2L);
        assertThat(before).containsEntry("non_ci_outcome", "PASS").containsEntry("non_ci_run_id", local.id())
                .containsEntry("non_ci_publish_seq", 1L);
        for (String kept : List.of("non_ci_outcome", "non_ci_flaky_flag", "non_ci_run_id", "non_ci_publish_seq", "non_ci_result_at")) {
            assertThat(after.get(kept)).as(kept).isEqualTo(before.get(kept));
            assertThat(stateOf(cases.get(1)).getFirst().get(kept)).as("%s of a case that only CI ran", kept).isNull();
        }

        Run oauth = applied(3, TestRunSource.OAUTH, 3, List.of(result(0, TestOutcome.ERROR)));
        assertThat(stateOf(cases.getFirst()).getFirst()).containsEntry("outcome", "ERROR").containsEntry("last_run_id", oauth.id())
                .containsEntry("non_ci_outcome", "ERROR").containsEntry("non_ci_run_id", oauth.id())
                .containsEntry("non_ci_publish_seq", 3L);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10466")
    @ParameterizedTest
    @EnumSource(value = TestRunSource.class, names = {"LOCAL", "CI"})
    @DisplayName("a skipped result leaves the state of its case as the result before it set it, and a case that was only skipped gets "
            + "no state; the next result that is not a skip moves the state again")
    void aSkipMovesNoState(TestRunSource source) {
        Run passed = applied(1, source, 1, List.of(result(0, TestOutcome.PASS)));
        List<Map<String, @Nullable Object>> before = stateOf(cases.getFirst());

        applied(2, source, 2, List.of(result(0, TestOutcome.SKIP), result(1, TestOutcome.SKIP)));

        assertThat(stateOf(cases.getFirst())).isEqualTo(before);
        assertThat(stateOf(cases.getFirst()).getFirst()).containsEntry("last_run_id", passed.id());
        assertThat(stateOf(cases.get(1))).isEmpty();

        Run failed = applied(3, source, 3, List.of(result(0, TestOutcome.FAIL)));
        assertThat(stateOf(cases.getFirst())).singleElement().satisfies(state -> assertThat(state)
                .containsEntry("outcome", "FAIL").containsEntry("last_run_id", failed.id()).containsEntry("publish_seq", 3L));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10467")
    @Test
    @DisplayName("a skipped result takes no place in the window of the latest results of a case, so the passes on retry before it count")
    void aSkipTakesNoPlaceInTheWindow() {
        String id = cases.getFirst();
        published(1, milestone, List.of(new Result(id, 1, TestOutcome.PASS, true, 2, 10L, null)));
        published(2, milestone, List.of(result(0, TestOutcome.SKIP)));
        published(3, milestone, List.of(new Result(id, 1, TestOutcome.PASS, true, 2, 10L, null)));

        assertThat(runs.flakyInWindow(project, milestone, List.of(id), 2)).isEqualTo(Map.of(id, 2));
        assertThat(runs.flakyInWindow(project, milestone, List.of(id), 2, false)).isEqualTo(Map.of(id, 2));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9991")
    @Test
    @DisplayName("the latest state of a case leaves a milestone; the other cases and the other milestone keep theirs")
    void aCaseStateIsDeleted() {
        published(1, milestone, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.FAIL), result(2, TestOutcome.ERROR)));
        published(2, later, List.of(result(0, TestOutcome.PASS)));

        ctx.txVoid(() -> runs.deleteCaseStates(project, milestone, List.of(cases.getFirst())));
        assertThat(runs.countedStates(project, milestone)).containsOnlyKeys(cases.get(1), cases.get(2));
        assertThat(runs.countedStates(project, later)).containsOnlyKeys(cases.get(0));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10443")
    @Test
    @DisplayName("the active, enabled cases of a milestone are counted by their result, each pass on a retry on its own, and the "
            + "first case of a run that left the milestone is named: switched off, retired or unlinked")
    void theCasesAreCountedAndARunIsCheckedAgainstTheMilestone() {
        assertThat(runs.stateCounts(project, milestone, false)).containsExactly(new StateCount(null, false, null, 3));
        Run run = published(1, milestone, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.FAIL),
                new Result(cases.get(2), 1, TestOutcome.PASS, true, 2, 10L, null)));

        for (boolean includeCi : new boolean[] {false, true}) {
            assertThat(runs.stateCounts(project, milestone, includeCi)).containsExactlyInAnyOrder(
                    new StateCount(TestOutcome.PASS, false, null, 1), new StateCount(TestOutcome.FAIL, false, null, 1),
                    new StateCount(TestOutcome.PASS, true, cases.get(2), 1));
        }
        assertThat(runs.countedStatesAmong(project, milestone, List.of(cases.get(1)))).containsOnlyKeys(cases.get(1));
        assertThat(runs.caseNotInMilestone(project, milestone, run.id())).isEmpty();

        change("UPDATE test_case_milestone SET disabled_flag = 1 WHERE milestone_id = ? AND case_id = ?", milestone, cases.get(2));
        assertThat(runs.caseNotInMilestone(project, milestone, run.id())).contains(cases.get(2));
        change("UPDATE test_case SET state = ? WHERE id = ?", TestCaseState.RETIRED.name(), cases.get(1));
        assertThat(runs.caseNotInMilestone(project, milestone, run.id())).contains(cases.get(1));
        assertThat(runs.stateCounts(project, milestone, false)).containsExactly(new StateCount(TestOutcome.PASS, false, null, 1));
        change("DELETE FROM test_case_milestone WHERE milestone_id = ? AND case_id = ?", milestone, cases.get(0));
        assertThat(runs.caseNotInMilestone(project, milestone, run.id())).contains(cases.getFirst());
        assertThat(runs.stateCounts(project, milestone, false)).isEmpty();
    }

    private void change(String sql, Object... params) {
        ctx.txVoid(() -> assertThat(ctx.jdbc().sql(sql).params(params).update()).isEqualTo(1));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7475")
    @Test
    @DisplayName("putting the summary of a milestone writes it when it is missing and otherwise replaces its counts and bumps its "
            + "version")
    void theSummaryOfAMilestoneIsPut() {
        ctx.txVoid(() -> {
            ctx.jdbc().sql("DELETE FROM test_ms_summary WHERE project_id = :project AND milestone_id = :milestone")
                    .param("project", project).param("milestone", later).update();
            runs.putSummary(new TestRunRepository.Summary(project, later, 3, 1, 1, 1, 7, 0));
        });
        assertThat(runs.summary(project, later)).contains(new TestRunRepository.Summary(project, later, 3, 1, 1, 1, 7, 0));

        ctx.txVoid(() -> runs.putSummary(new TestRunRepository.Summary(project, later, 3, 2, 0, 0, 8, 0)));
        assertThat(runs.summary(project, later)).contains(new TestRunRepository.Summary(project, later, 3, 2, 0, 0, 8, 1));
        assertThat(runs.summaries(project)).containsOnlyKeys(milestone, later);
    }
}
