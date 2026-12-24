// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsFlow;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;

/**
 * Test cases of a project: syncing the tests of a suite with their cases and milestone links (idempotency, Anti-Gaming hard
 * refusals, and unlink/relink linked_seq guards) and runs written inline (results, replays, and standings).
 */
@VeridgerKind("INT")
@LedgerServiceTest
class TestCaseCoreTest {

    private static final String MILESTONE = "15.1.0";

    private static TestSyncService tests(Scenario s) {
        return s.bean(TestSyncService.class);
    }

    private static void enable(Scenario s) {
        TestRuns.enable(s, MILESTONE);
    }

    /** The titles of the cases suite::case1 to {@code count}. */
    private static String[] titles(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> "suite::case" + i).toArray(String[]::new);
    }

    private static TestSyncResult sync(Scenario s, List<TestInput> tests) {
        return TestRuns.sync(s, MILESTONE, tests);
    }

    private static TestResultsResult run(Scenario s, @Nullable String runKey, ResultInput... results) {
        return tests(s).results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), s.projectId(), null,
                MILESTONE, runKey, "linux", List.of(results), Scenario.REASON));
    }

    private static ResultInput pass(Scenario s, String title) {
        return TestRuns.result(s, title, "PASS");
    }

    private static ResultInput flaky(Scenario s, String title, String outcome) {
        return new ResultInput(TestRuns.caseId(s, title), outcome, true, null, null, null, null);
    }

    private static ResultInput fail(Scenario s, String title) {
        return new ResultInput(TestRuns.caseId(s, title), "FAIL", null, null, null, "expected 1 but was 2", null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8724")
    @Test
    @DisplayName("TCM-APP-01: a project without test cases refuses a sync; the first sync links the cases <CODE>-TC-<KIND>-<NNNN> to their tests and the milestone, and the same suite again in another order changes nothing")
    void firstSyncAndReplay(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync");
        s.ensureMilestone(MILESTONE);
        Expect.fails(() -> sync(s, List.of(new TestInput("a::one", "UNIT", List.of(), null, null, null))),
                TransitionCode.TESTS_DISABLED);
        enable(s);

        TestInput two = TestRuns.test(s, "b::two", false);
        TestInput one = TestRuns.test(s, "a::one", false);
        TestInput three = TestRuns.test(s, "c::three", true);
        assertThat(two.caseIds()).containsExactly(s.code() + "-TC-UNIT-0001");
        TestSyncResult first = sync(s, List.of(two, one, three));
        assertThat(first.suite()).isEqualTo("backend");
        assertThat(first.tests()).isEqualTo(3);
        assertThat(first.linkedCases()).isEqualTo(3);
        assertThat(first.unnumbered()).isZero();
        assertThat(first.unlinkedCases()).isZero();
        assertThat(first.milestoneLinked()).isEqualTo(3);
        assertThat(first.milestoneDisabled()).isEqualTo(1);
        assertThat(first.milestoneIds()).hasSize(1);
        assertThat(first.historyId()).isNotNull();
        assertThat(s.testCaseCountInProject()).isEqualTo(3);
        assertThat(s.testCaseMilestoneCountInProject())
                .isEqualTo(3);

        // the same tests in another order change no link
        TestSyncResult again = sync(s, List.of(three, one, two));
        assertThat(again.linkedCases()).isEqualTo(3);
        assertThat(again.milestoneLinked()).isZero();
        assertThat(again.unlinkedCases()).isZero();
        // c::three was disabled by the first sync already: this sync disables no link
        assertThat(again.milestoneDisabled()).isZero();
        assertThat(again.historyId()).as("a sync that changes nothing writes no history").isNull();
        assertThat(s.testCaseCountInProject()).isEqualTo(3);
        assertThat(s.testCaseMilestoneCountInProject())
                .isEqualTo(3);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9903")
    @Test
    @DisplayName("TCM-APP-02: a later sync tells the cases that lost their test, the tests without a number and the links it disabled, while an unmet case cannot be disabled")
    void differences(Scenario s) {
        enable(s);
        TestRuns.sync(s, MILESTONE, titles(4));
        TestInput one = TestRuns.test(s, "suite::case1", false);
        TestInput three = TestRuns.test(s, "suite::case3", false);

        // Disabling an unmet case on a gated active milestone is refused immediately by Anti-Gaming
        var blockedOff = Expect.failure(() -> sync(s, List.of(one, TestRuns.test(s, "suite::case2", true), three)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blockedOff).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        run(s, null, pass(s, "suite::case1"));
        // the message of an inline result carries no ledger id, as the message of a file of results does not
        run(s, "rk-message", new ResultInput(TestRuns.caseId(s, "suite::case3"), "FAIL", null, null, null,
                "broke while " + s.code() + "-I-0001 was open", null));
        assertThat(s.ctx().jdbc().sql("SELECT r.message FROM test_result r JOIN test_run u ON u.id = r.run_id "
                + "WHERE u.project_id = ? AND u.run_key = ?").params(s.projectId(), "rk-message").query(String.class)
                .single()).isEqualTo("broke while [id] was open");

        // case1 is met and may be turned off, case2 has another test, case3 and case4 have none, and one test has no number
        TestSyncResult r = sync(s, List.of(TestRuns.test(s, "suite::case1", true),
                new TestInput("suite::renamed", "UNIT", List.of(TestRuns.caseId(s, "suite::case2")), null, null, null),
                TestRuns.test(s, "suite::extra", false), new TestInput("suite::bare", "INT", null, null, null, null)));
        assertThat(r.tests()).isEqualTo(4);
        assertThat(r.linkedCases()).isEqualTo(3);
        assertThat(r.unnumbered()).isEqualTo(1);
        assertThat(r.unnumberedTests()).containsExactly(new TestSyncResult.UnnumberedTest("suite::bare", "INT"));
        assertThat(r.unlinkedCases()).isEqualTo(2);
        assertThat(r.casesWithoutTest()).containsExactlyInAnyOrder(
                new TestSyncResult.CaseWithoutTest(TestRuns.caseId(s, "suite::case3"), "suite::case3"),
                new TestSyncResult.CaseWithoutTest(TestRuns.caseId(s, "suite::case4"), "suite::case4"));
        assertThat(r.milestoneLinked()).isEqualTo(1);
        assertThat(r.milestoneDisabled()).isEqualTo(1);
        // a case without a test stays in the milestone
        assertThat(s.testCaseMilestoneCountInProject()).isEqualTo(5);

        var twice = Expect.failure(() -> sync(s, List.of(one, one)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.TEST_KEY_TWICE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7385")
    @Test
    @DisplayName("TCM-APP-03: Anti-Gaming refuses unlinking or disabling unmet cases on a gated active milestone; met cases can be unlinked and relinking them resets their standing via linked_seq")
    void antiGamingUnlinkAndRelink(Scenario s) {
        enable(s);
        TestRuns.sync(s, MILESTONE, titles(20));
        String milestoneId = s.bean(MilestoneService.class).list(s.projectId(), true).getFirst().id();

        // Taking an unmet case out is refused without changing milestone links
        var blocked = Expect.failure(() -> TestRuns.unlink(s, "suite::case20", milestoneId),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blocked).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(s.testCaseMilestoneCountInProject())
                .isEqualTo(20);

        // Passing all 20 cases lets 2 met cases be unlinked
        run(s, null, Stream.of(titles(20)).map(title -> pass(s, title)).toArray(ResultInput[]::new));
        TestRuns.unlink(s, "suite::case19", milestoneId);
        TestRuns.unlink(s, "suite::case20", milestoneId);
        assertThat(s.testCaseMilestoneCountInProject())
                .isEqualTo(18);

        // Syncing all 20 cases again re-links the 2 cases with a fresh linked_seq (NOT_RUN)
        TestSyncResult back = sync(s, TestRuns.tests(s, titles(20)));
        assertThat(back.milestoneLinked()).isEqualTo(2);
        assertThat(back.linkedCases()).isEqualTo(20);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = ? AND pass_count = 18 "
                + "AND not_run_count = 2").param(s.projectId()).query(Long.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7386")
    @Test
    @DisplayName("TCM-APP-04: a run requires linked cases on the milestone; adding another case preserves prior passes on existing cases while the new case starts not run")
    void runsCountTowardTheMilestone(Scenario s) {
        enable(s);
        List<TestInput> three = TestRuns.tests(s, "a::one", "b::two", "c::three");
        var none = Expect.failure(() -> run(s, null, pass(s, "a::one")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(none).reason()).isEqualTo(ValidationReason.TEST_MILESTONE_EMPTY);

        sync(s, three);
        TestResultsResult r = run(s, null, pass(s, "a::one"), fail(s, "b::two"));
        assertThat(r.runId()).isEqualTo(s.code() + "-TR-0001");
        assertThat(r.pass()).isEqualTo(1);
        assertThat(r.fail()).isEqualTo(1);
        assertThat(r.members()).isEqualTo(3);
        assertThat(r.met()).isEqualTo(1);
        assertThat(r.unmet()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = ? AND pass_count = 1 AND fail_count = 1 "
                + "AND not_run_count = 1").param(s.projectId()).query(Long.class).single()).isEqualTo(1);

        // the later run wins for the cases it holds
        TestResultsResult later = run(s, null, pass(s, "b::two"), pass(s, "c::three"));
        assertThat(later.met()).isEqualTo(3);
        assertThat(later.unmet()).isZero();

        // linking a 4th case preserves passes on existing cases while the newly linked case starts not run
        TestRuns.sync(s, MILESTONE, "a::one", "b::two", "c::three", "d::four");
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = ? AND member_count = 4 "
                + "AND pass_count = 3 AND not_run_count = 1").param(s.projectId()).query(Long.class).single()).isEqualTo(1);
        TestResultsResult after = run(s, null, pass(s, "d::four"));
        assertThat(after.members()).isEqualTo(4);
        assertThat(after.met()).isEqualTo(4);
        assertThat(after.unmet()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8725")
    @Test
    @DisplayName("TCM-APP-05: a run key answers the same run again and refuses other results; a case outside the plan, a case given twice and a flaky failure are refused; a case that passes only on retries in 3 of its last 5 results is unstable")
    void runKeysRefusalsAndFlaky(Scenario s) {
        enable(s);
        TestRuns.sync(s, MILESTONE, "a::one", "b::two");
        TestRuns.newCase(s, "z::none");
        TestResultsResult first = run(s, "ci-42", pass(s, "a::one"));
        TestResultsResult replay = run(s, "ci-42", pass(s, "a::one"));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.runId()).isEqualTo(first.runId());
        assertThat(replay.historyId()).isNull();
        var reused = Expect.failure(() -> run(s, "ci-42", fail(s, "a::one")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(reused).reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED);

        var outside = Expect.failure(() -> run(s, null, pass(s, "z::none")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(outside).reason()).isEqualTo(ValidationReason.TEST_CASE_NOT_IN_MILESTONE);
        var twice = Expect.failure(() -> run(s, null, pass(s, "a::one"), fail(s, "a::one")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.LISTED_TWICE);
        var flakyFail = Expect.failure(() -> run(s, null, flaky(s, "a::one", "FAIL")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(flakyFail).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        assertThat(s.testRunCountInProject()).isEqualTo(1);

        assertThat(run(s, null, flaky(s, "b::two", "PASS")).met()).isEqualTo(2);
        assertThat(run(s, null, flaky(s, "b::two", "PASS")).met()).isEqualTo(2);
        TestResultsResult third = run(s, null, flaky(s, "b::two", "PASS"));
        assertThat(third.met()).isEqualTo(1);
        assertThat(third.unmet()).isEqualTo(1);
        // a clean pass ends it
        assertThat(run(s, null, pass(s, "b::two")).met()).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8726")
    @Test
    @DisplayName("TCM-APP-09: a server that keeps no files refuses a run that would come as a file and an ingest id with TEST_INGEST_OFF, and nothing is begun")
    void filesAreOffWithoutAttachments(Scenario s) {
        enable(s);
        TestRuns.sync(s, MILESTONE, "a::one");
        var upload = Expect.failure(() -> tests(s).results(Scenario.AUTHOR, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, "ci-1", "linux", null,
                new TestResultsCommand.UploadInput(10L, "0".repeat(64), "TEST_NDJSON"), null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(upload).reason()).isEqualTo(ValidationReason.TEST_INGEST_OFF);
        var ingest = Expect.failure(() -> s.bean(TestResultsFlow.class).record(Scenario.AUTHOR, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null, null,
                UUID.randomUUID().toString(), Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(ingest).reason()).isEqualTo(ValidationReason.TEST_INGEST_OFF);
        assertThat(s.testRunCountInProject()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8727")
    @Test
    @DisplayName("TCM-APP-10: legacy deliverable and task bundles do not grant test_sync, test_upload, or test_scope")
    void legacyBundlesDoNotAutoGrantTestScopes(Scenario s) {
        enable(s);
        List<TestInput> tests = TestRuns.tests(s, "a::one", "b::two");
        sync(s, tests);
        String taskId = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null,
                0L, Fields.of(s.taskFields("scoped")), Scenario.REASON, MILESTONE)).id();
        String legacyActor = s.actorWith("issue", "spec", "task", "deliverable");

        var syncDenied = Expect.failure(() -> tests(s).sync(legacyActor, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, "backend", tests,
                "commit legacy", Scenario.REASON)),
                TrustCode.SESSION_NOT_GRANTED);
        assertThat(syncDenied.details()).containsEntry("scope", List.of("test_sync"));

        var uploadDenied = Expect.failure(() -> tests(s).results(legacyActor, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, "legacy-run", "linux",
                List.of(pass(s, "a::one")), Scenario.REASON)), TrustCode.SESSION_NOT_GRANTED);
        assertThat(uploadDenied.details()).containsEntry("scope", List.of("test_upload"));

        var scopeDenied = Expect.failure(() -> s.bean(BatchService.class).batch(legacyActor, Scenario.uuid(),
                List.of(TestRuns.rule(s, "task", taskId, null, "TAG", "a"))), TrustCode.SESSION_NOT_GRANTED);
        assertThat(scopeDenied.details()).containsEntry("scope", List.of("test_scope"));
    }
}
