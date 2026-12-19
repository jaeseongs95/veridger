// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.database.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

/** The test runs of a milestone, their shards and results, the latest state of each case and the summary of the milestone, as they are listed and paged. */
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
        ctx.tx(() -> {
            MilestoneRepository milestones = ctx.bean(MilestoneRepository.class);
            milestones.insert(project, milestone, "1.0", "first");
            milestones.insert(project, later, "2.0", "second");
            return null;
        });
        cases = List.of(code + "-TC-UNIT-0001", code + "-TC-UNIT-0002", code + "-TC-UNIT-0003");
        String[] titles = {"login works", "logout 100% clean", "search finds"};
        List<TestCaseRepository.Case> rows = new ArrayList<>();
        for (int n = 0; n < cases.size(); n++) {
            String ref = "pkg.Suite.case" + (n + 1) + "()";
            String hash = Sha256.ofText(ref).hex();
            rows.add(new TestCaseRepository.Case(cases.get(n), project, "UNIT", n + 1, n + 1, titles[n], "purpose " + (n + 1), null, null,
                    null, TestCasePriority.P2, ref, hash, hash, "junit5", "src/Suite.java", null, null, TestCaseState.ACTIVE, 0,
                    Seed.ALICE.value(), T0, Seed.ALICE.value(), T0));
        }
        ctx.tx(() -> {
            TestCaseRepository catalog = ctx.bean(TestCaseRepository.class);
            catalog.insertCases(rows);
            for (String each : List.of(milestone, later)) {
                long seq = runs.ensureSummary(project, each).publishSeq();
                catalog.linkCases(cases.stream().map(id -> new TestCaseRepository.MilestoneLink(project, id, each, false, seq,
                        Seed.ALICE.value(), T0)).toList());
            }
            return null;
        });
    }

    private Run run(long no, String milestoneId, TestRunSource source, TestRunState state) {
        Run run = new Run(code + "-TR-" + String.format(Locale.ROOT, "%04d", no), project, milestoneId, no, "rk-" + no, SHA, "linux",
                source, null, null, null, 1, state, null, 0, 0, 0, 0, 0, Seed.ALICE.value(), T0.plusSeconds(no), null, 0);
        ctx.tx(() -> {
            runs.insertRun(run);
            return null;
        });
        return run;
    }

    private Run published(long no, String milestoneId, List<Result> results) {
        Run run = run(no, milestoneId, TestRunSource.LOCAL, TestRunState.OPEN);
        ctx.tx(() -> {
            runs.insertResults(run.id(), results);
            long seq = runs.nextPublishSeq(runs.summary(project, milestoneId).orElseThrow());
            runs.publish(run, seq, 0, 0, 0, 0, 0, T0.plusSeconds(100 + no));
            runs.applyResults(project, milestoneId, run, results, seq, T0.plusSeconds(100 + no));
            return null;
        });
        return run;
    }

    private Result result(int caseIndex, TestOutcome outcome) {
        return new Result(cases.get(caseIndex), 1, outcome, false, 1, 10L, outcome == TestOutcome.PASS ? null : "it broke");
    }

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
        assertThat(runs.runPage(project, null, null, null, Long.MAX_VALUE, 10)).extracting(Run::runNo).containsExactly(4L, 3L, 2L, 1L);
        assertThat(runs.runPage(project, null, TestRunState.OPEN, null, Long.MAX_VALUE, 10)).extracting(Run::runNo)
                .containsExactly(4L, 3L, 1L);
        assertThat(runs.runPage(project, null, null, TestRunSource.CI, Long.MAX_VALUE, 10)).extracting(Run::runNo)
                .containsExactly(3L, 2L);
        assertThat(runs.runPage(project, milestone, TestRunState.OPEN, TestRunSource.LOCAL, Long.MAX_VALUE, 10)).extracting(Run::runNo)
                .containsExactly(1L);
    }

    @Test
    @DisplayName("the shards of a run are recorded once each and listed in their order with their hash and row count")
    void shardsOfARun() {
        Run run = run(1, milestone, TestRunSource.CI, TestRunState.OPEN);
        ctx.spy().clear();
        ctx.tx(() -> {
            assertThat(runs.insertShard(run.id(), 2, "c".repeat(64), 5, "ci:1", T0)).isTrue();
            assertThat(runs.insertShard(run.id(), 1, SHA, 3, "ci:1", T0)).isTrue();
            assertThat(runs.insertShard(run.id(), 1, SHA, 3, "ci:1", T0)).isFalse();
            return null;
        });
        assertThat(ctx.spy().statements()).as("one insert that skips a taken key per shard, no read of the key before it")
                .filteredOn(sql -> sql.contains("test_run_shard")).hasSize(3)
                .allSatisfy(sql -> assertThat(sql).startsWith("INSERT INTO test_run_shard").contains("ON CONFLICT"));

        assertThat(runs.shardsOf(run.id())).containsExactly(new TestRunRepository.Shard(1, SHA, 3),
                new TestRunRepository.Shard(2, "c".repeat(64), 5));
        assertThat(runs.shards(run.id())).isEqualTo(2);
        assertThat(runs.shardsOf("none")).isEmpty();
    }

    @Test
    @DisplayName("a page of results is in case order after a case, filtered to the unmet ones, to one outcome, or to a text in the id, "
            + "title, purpose or test reference of the case, the text taken literally")
    void resultsArePaged() {
        Run run = run(1, milestone, TestRunSource.LOCAL, TestRunState.OPEN);
        ctx.tx(() -> {
            runs.insertResults(run.id(), List.of(result(2, TestOutcome.SKIP), result(0, TestOutcome.PASS), result(1, TestOutcome.FAIL)));
            return null;
        });

        assertThat(runs.resultPage(run.id(), "", false, 10)).extracting(Result::caseId).containsExactlyElementsOf(cases);
        assertThat(runs.resultPage(run.id(), cases.get(0), false, 1)).extracting(Result::caseId).containsExactly(cases.get(1));
        assertThat(runs.resultPage(run.id(), "", true, 10)).extracting(Result::caseId).containsExactly(cases.get(1), cases.get(2));
        assertThat(runs.resultPage(run.id(), "", false, TestOutcome.SKIP, null, 10)).extracting(Result::caseId)
                .containsExactly(cases.get(2));
        assertThat(runs.resultPage(run.id(), "", false, null, "LOGIN", 10)).as("title, any case").extracting(Result::caseId)
                .containsExactly(cases.get(0));
        assertThat(runs.resultPage(run.id(), "", false, null, "100%", 10)).as("a literal percent sign").extracting(Result::caseId)
                .containsExactly(cases.get(1));
        assertThat(runs.resultPage(run.id(), "", false, null, "n%s", 10)).as("a percent sign is no wildcard").isEmpty();
        assertThat(runs.resultPage(run.id(), "", false, null, "Suite.case3", 10)).as("test reference").extracting(Result::caseId)
                .containsExactly(cases.get(2));
        assertThat(runs.resultPage(run.id(), "", false, null, "purpose 2", 10)).extracting(Result::caseId)
                .containsExactly(cases.get(1));
        assertThat(runs.resultPage(run.id(), "", true, TestOutcome.FAIL, "UNIT-0002", 10)).extracting(Result::caseId)
                .containsExactly(cases.get(1));
    }

    @Test
    @DisplayName("the published results of a case across the milestones of a project are the newest run first, before a run number; "
            + "an unpublished run is not among them")
    void theResultsOfACaseAcrossMilestones() {
        Run first = published(1, milestone, List.of(result(0, TestOutcome.FAIL)));
        Run second = published(2, later, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.PASS)));
        Run open = run(3, milestone, TestRunSource.LOCAL, TestRunState.OPEN);
        ctx.tx(() -> {
            runs.insertResults(open.id(), List.of(result(0, TestOutcome.ERROR)));
            return null;
        });

        List<Map.Entry<Run, Result>> page = runs.caseResultsPage(project, cases.getFirst(), Long.MAX_VALUE, 10);
        assertThat(page).extracting(entry -> entry.getKey().id()).containsExactly(second.id(), first.id());
        assertThat(page).extracting(entry -> entry.getValue().outcome()).containsExactly(TestOutcome.PASS, TestOutcome.FAIL);
        assertThat(page.getFirst().getKey().state()).isEqualTo(TestRunState.PUBLISHED);
        assertThat(runs.caseResultsPage(project, cases.get(0), 2, 10)).extracting(entry -> entry.getKey().id())
                .containsExactly(first.id());
        assertThat(runs.caseResultsPage(project, cases.get(0), Long.MAX_VALUE, 1)).hasSize(1);
        assertThat(runs.caseResultsPage(project, cases.get(2), Long.MAX_VALUE, 10)).isEmpty();
    }

    @Test
    @DisplayName("the latest state of a case leaves a milestone alone or with others; the other milestone keeps its own")
    void caseStatesAreDeleted() {
        published(1, milestone, List.of(result(0, TestOutcome.PASS), result(1, TestOutcome.FAIL), result(2, TestOutcome.SKIP)));
        published(2, later, List.of(result(0, TestOutcome.PASS)));

        ctx.tx(() -> {
            runs.deleteCaseState(project, milestone, cases.getFirst());
            return null;
        });
        assertThat(runs.countedStates(project, milestone)).containsOnlyKeys(cases.get(1), cases.get(2));
        ctx.tx(() -> {
            runs.deleteCaseStates(project, milestone, List.of(cases.get(1), cases.get(2)));
            return null;
        });
        assertThat(runs.countedStates(project, milestone)).isEmpty();
        assertThat(runs.countedStates(project, later)).containsOnlyKeys(cases.get(0));
    }

    @Test
    @DisplayName("putting the summary of a milestone writes it when it is missing and otherwise replaces its counts and bumps its "
            + "version")
    void theSummaryOfAMilestoneIsPut() {
        ctx.tx(() -> {
            ctx.bean(JdbcClient.class).sql("DELETE FROM test_ms_summary WHERE project_id = :project AND milestone_id = :milestone")
                    .param("project", project).param("milestone", later).update();
            runs.putSummary(new TestRunRepository.Summary(project, later, 3, 1, 1, 1, 0, 7, 0));
            return null;
        });
        assertThat(runs.summary(project, later)).contains(new TestRunRepository.Summary(project, later, 3, 1, 1, 1, 0, 7, 0));

        ctx.tx(() -> {
            runs.putSummary(new TestRunRepository.Summary(project, later, 3, 2, 0, 0, 1, 8, 0));
            return null;
        });
        assertThat(runs.summary(project, later)).contains(new TestRunRepository.Summary(project, later, 3, 2, 0, 0, 1, 8, 1));
        assertThat(runs.summaries(project)).containsOnlyKeys(milestone, later);
    }
}
