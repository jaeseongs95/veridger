// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestResultsFlow;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncCommand.RenameInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.WriteResult.TestResultsResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.testing.TestOwners;

/**
 * Test cases of a project: syncing the plan of a milestone from a manifest (the catalog, revisions, differences, renames
 * and the hold on large removals) and runs written inline (results, replays and what counts toward the milestone).
 */
@LedgerServiceTest
class TestCaseCoreTest {

    private static final String MILESTONE = "15.1.0";

    private static TestSyncService tests(Scenario s) {
        return s.bean(TestSyncService.class);
    }

    private static void enable(Scenario s) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
        s.ensureMilestone(MILESTONE);
    }

    private static CaseInput tc(String key) {
        return new CaseInput(key, "junit", null, null, null, null);
    }

    private static CaseInput off(String key) {
        return new CaseInput(key, "junit", null, null, null, true);
    }

    private static List<CaseInput> keys(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> tc("suite::case" + i)).toList();
    }

    private static TestSyncResult sync(Scenario s, List<CaseInput> cases, RenameInput... renames) {
        return tests(s).sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null,
                MILESTONE, cases, List.of(renames), "commit abc", Scenario.REASON));
    }

    private static TestResultsResult run(Scenario s, String runKey, ResultInput... results) {
        return tests(s).results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), s.projectId(), null,
                MILESTONE, runKey, "linux", List.of(results), Scenario.REASON));
    }

    private static ResultInput pass(String key) {
        return new ResultInput(null, key, "PASS", null, null, 12L, null);
    }

    private static ResultInput flaky(String key) {
        return new ResultInput(null, key, "PASS", true, null, null, null);
    }

    private static ResultInput fail(String key) {
        return new ResultInput(null, key, "FAIL", null, null, null, "expected 1 but was 2");
    }

    @Test
    @DisplayName("TCM-APP-01: a project without test cases refuses a sync and a run; the first sync makes the catalog and a published revision, and the same manifest again answers it unchanged")
    void firstSyncAndReplay(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync");
        Expect.failure(() -> sync(s, keys(2)), TransitionCode.TESTS_DISABLED);
        enable(s);

        TestSyncResult first = sync(s, List.of(tc("b::two"), tc("a::one"), off("c::three")));
        assertThat(first.state()).isEqualTo("PUBLISHED");
        assertThat(first.unchanged()).isFalse();
        assertThat(first.revisionId()).isEqualTo(s.code() + "-TP-0001");
        assertThat(first.headRevisionId()).isEqualTo(first.revisionId());
        assertThat(first.members()).isEqualTo(3);
        assertThat(first.added()).isEqualTo(3);
        assertThat(first.disabled()).isEqualTo(1);
        assertThat(first.newCases()).isEqualTo(3);
        assertThat(first.historyId()).isNotNull();
        assertThat(s.count("SELECT COUNT(*) FROM test_case WHERE project_id = ?", s.projectId())).isEqualTo(3);
        assertThat(s.count("SELECT COUNT(*) FROM test_case WHERE project_id = ? AND id = ?", s.projectId(),
                s.code() + "-TC-000001")).isEqualTo(1);

        // the same cases in another order are the same manifest: nothing new is written
        TestSyncResult again = sync(s, List.of(off("c::three"), tc("a::one"), tc("b::two")));
        assertThat(again.unchanged()).isTrue();
        assertThat(again.revisionId()).isEqualTo(first.revisionId());
        assertThat(again.historyId()).isNull();
        assertThat(s.count("SELECT COUNT(*) FROM test_plan_rev WHERE project_id = ?", s.projectId())).isEqualTo(1);
        assertThat(s.count("SELECT COUNT(*) FROM history WHERE entity = 'TEST_PLAN' AND entity_id = ?",
                first.revisionId())).isEqualTo(1);
    }

    @Test
    @DisplayName("TCM-APP-02: a revision records what it adds, removes, turns off and on, and a declared rename keeps the case's history; a key given twice, a rename to a key not in the manifest and a ledger id as a key are refused")
    void differencesAndRenames(Scenario s) {
        enable(s);
        List<CaseInput> base = new ArrayList<>(keys(20));
        base.add(tc("old::name"));
        sync(s, base);

        List<CaseInput> next = new ArrayList<>(keys(19));
        next.add(tc("new::name"));
        next.add(tc("suite::extra"));
        next.set(0, off("suite::case1"));
        TestSyncResult r = sync(s, next, new RenameInput("old::name", "new::name"));
        // a case turned off in the source leaves what the milestone counts only by review
        assertThat(r.state()).isEqualTo("HELD");
        assertThat(r.heldReason()).isEqualTo("turns off 1 case in the source");
        assertThat(r.renamed()).isEqualTo(1);
        assertThat(r.added()).isEqualTo(1);
        assertThat(r.removed()).isEqualTo(1);
        assertThat(r.disabled()).isEqualTo(1);
        assertThat(s.count("SELECT COUNT(*) FROM test_plan_diff WHERE rev_id = ?", r.revisionId())).isEqualTo(5);
        assertThat(s.count("SELECT COUNT(*) FROM test_plan_diff WHERE rev_id = ? AND change_kind = 'DISABLED'",
                r.revisionId())).isEqualTo(1);
        assertThat(s.count("SELECT COUNT(*) FROM test_case_alias WHERE rev_id = ?", r.revisionId())).isEqualTo(1);

        var twice = Expect.failure(() -> sync(s, List.of(tc("x::1"), tc("x::1"))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.TEST_KEY_TWICE);
        var missing = Expect.failure(() -> sync(s, List.of(tc("x::1")), new RenameInput("x::0", "x::2")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(missing).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        var ledgerId = Expect.failure(() -> sync(s, List.of(tc(s.code() + "-T-0001"))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(ledgerId).reason()).isEqualTo(ValidationReason.TEST_KEY_LEDGER_ID);
    }

    @Test
    @DisplayName("TCM-APP-03: a revision that removes or turns off more than 10 percent of the head waits for a reviewer and leaves the head; the same manifest again answers the held revision, and an older manifest makes a new revision")
    void heldAndRevert(Scenario s) {
        enable(s);
        TestSyncResult first = sync(s, keys(20));

        // 20 cases allow 2 removals: 2 removed and 1 turned off is 3
        List<CaseInput> cut = new ArrayList<>(keys(18));
        cut.set(0, off("suite::case1"));
        TestSyncResult held = sync(s, cut);
        assertThat(held.state()).isEqualTo("HELD");
        assertThat(held.heldReason()).contains("3 of the 20");
        assertThat(held.headRevisionId()).isEqualTo(first.revisionId());
        assertThat(sync(s, cut).revisionId()).isEqualTo(held.revisionId());

        // two removals of met cases pass; a removed case that is not met would wait for a reviewer
        run(s, null, keys(20).stream().map(c -> pass(c.key())).toArray(ResultInput[]::new));
        TestSyncResult small = sync(s, keys(18));
        assertThat(small.state()).isEqualTo("PUBLISHED");
        assertThat(small.headRevisionId()).isEqualTo(small.revisionId());

        // back to the first manifest: a new revision that adds the two again
        TestSyncResult back = sync(s, keys(20));
        assertThat(back.unchanged()).isFalse();
        assertThat(back.revisionId()).isNotEqualTo(first.revisionId());
        assertThat(back.added()).isEqualTo(2);
        assertThat(back.newCases()).isZero();
        assertThat(back.headRevisionId()).isEqualTo(back.revisionId());
    }

    @Test
    @DisplayName("TCM-APP-04: a run needs a plan; its results count toward the head, a case left out of the run is not run, and a run of an earlier revision stops counting once the head moves")
    void runsCountTowardTheHead(Scenario s) {
        enable(s);
        var none = Expect.failure(() -> run(s, null, pass("a::one")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(none).reason()).isEqualTo(ValidationReason.TEST_PLAN_MISSING);

        TestSyncResult plan = sync(s, List.of(tc("a::one"), tc("b::two"), tc("c::three")));
        TestResultsResult r = run(s, null, pass("a::one"), fail("b::two"));
        assertThat(r.runId()).isEqualTo(s.code() + "-TR-0001");
        assertThat(r.revisionId()).isEqualTo(plan.revisionId());
        assertThat(r.pass()).isEqualTo(1);
        assertThat(r.fail()).isEqualTo(1);
        assertThat(r.members()).isEqualTo(3);
        assertThat(r.met()).isEqualTo(1);
        assertThat(r.unmet()).isEqualTo(2);
        assertThat(s.count("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = ? AND pass_count = 1 AND fail_count = 1 "
                + "AND not_run_count = 1", s.projectId())).isEqualTo(1);

        // the later run wins for the cases it holds
        TestResultsResult later = run(s, null, pass("b::two"), pass("c::three"));
        assertThat(later.met()).isEqualTo(3);
        assertThat(later.unmet()).isZero();

        // a new revision starts the count again
        sync(s, List.of(tc("a::one"), tc("b::two"), tc("c::three"), tc("d::four")));
        TestResultsResult after = run(s, null, pass("d::four"));
        assertThat(after.members()).isEqualTo(4);
        assertThat(after.met()).isEqualTo(1);
        assertThat(after.unmet()).isEqualTo(3);
    }

    @Test
    @DisplayName("TCM-APP-05: a run key answers the same run again and refuses other results; a case outside the plan, a case given twice and a flaky failure are refused; a case that passes only on retries in 3 of its last 5 results is unstable")
    void runKeysRefusalsAndFlaky(Scenario s) {
        enable(s);
        sync(s, List.of(tc("a::one"), tc("b::two")));
        TestResultsResult first = run(s, "ci-42", pass("a::one"));
        TestResultsResult replay = run(s, "ci-42", pass("a::one"));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.runId()).isEqualTo(first.runId());
        assertThat(replay.historyId()).isNull();
        var reused = Expect.failure(() -> run(s, "ci-42", fail("a::one")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(reused).reason()).isEqualTo(ValidationReason.TEST_RUN_KEY_REUSED);

        var outside = Expect.failure(() -> run(s, null, pass("z::none")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(outside).reason()).isEqualTo(ValidationReason.TEST_CASE_NOT_IN_PLAN);
        var twice = Expect.failure(() -> run(s, null, pass("a::one"), fail("a::one")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.LISTED_TWICE);
        var flakyFail = Expect.failure(() -> run(s, null, new ResultInput(null, "a::one", "FAIL", true, null, null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(flakyFail).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        assertThat(s.count("SELECT COUNT(*) FROM test_run WHERE project_id = ?", s.projectId())).isEqualTo(1);

        assertThat(run(s, null, flaky("b::two")).met()).isEqualTo(2);
        assertThat(run(s, null, flaky("b::two")).met()).isEqualTo(2);
        TestResultsResult third = run(s, null, flaky("b::two"));
        assertThat(third.met()).isEqualTo(1);
        assertThat(third.unmet()).isEqualTo(1);
        // a clean pass ends it
        assertThat(run(s, null, pass("b::two")).met()).isEqualTo(2);
    }

    @Test
    @DisplayName("TCM-APP-09: a server that keeps no files refuses a run that would come as a file and an ingest id with TEST_INGEST_OFF, and nothing is begun")
    void filesAreOffWithoutAttachments(Scenario s) {
        enable(s);
        sync(s, List.of(tc("a::one")));
        var upload = Expect.failure(() -> tests(s).results(Scenario.AUTHOR, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, "ci-1", "linux", null,
                new TestResultsCommand.UploadInput(10L, "0".repeat(64), "TEST_NDJSON"), null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(upload).reason()).isEqualTo(ValidationReason.TEST_INGEST_OFF);
        var ingest = Expect.failure(() -> s.bean(TestResultsFlow.class).record(Scenario.AUTHOR, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null, null,
                UUID.randomUUID().toString(), Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(ingest).reason()).isEqualTo(ValidationReason.TEST_INGEST_OFF);
        assertThat(s.count("SELECT COUNT(*) FROM test_run WHERE project_id = ?", s.projectId())).isZero();
    }

    @Test
    @DisplayName("TCM-APP-10: legacy deliverable and task bundles do not grant test_sync, test_upload, or test_scope")
    void legacyBundlesDoNotAutoGrantTestScopes(Scenario s) {
        enable(s);
        sync(s, List.of(tc("a::one")));
        String taskId = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null,
                0L, Fields.of(s.taskFields("scoped")), Scenario.REASON, MILESTONE)).id();
        String legacyActor = s.actorWith("issue", "spec", "task", "deliverable");

        var syncDenied = Expect.failure(() -> tests(s).sync(legacyActor, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, List.of(tc("a::one"), tc("b::two")),
                List.of(), "commit legacy", Scenario.REASON)), TrustCode.SESSION_NOT_GRANTED);
        assertThat(syncDenied.details()).containsEntry("scope", List.of("test_sync"));

        var uploadDenied = Expect.failure(() -> tests(s).results(legacyActor, new TestResultsCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, "legacy-run", "linux",
                List.of(pass("a::one")), Scenario.REASON)), TrustCode.SESSION_NOT_GRANTED);
        assertThat(uploadDenied.details()).containsEntry("scope", List.of("test_upload"));

        var scopeDenied = Expect.failure(() -> s.bean(BatchService.class).batch(legacyActor, Scenario.uuid(),
                List.of(new BatchOpInput.TestScope(s.projectId(), "task", taskId, "add", null, null, null, "PREFIX",
                        "a::", null, Scenario.REASON))), TrustCode.SESSION_NOT_GRANTED);
        assertThat(scopeDenied.details()).containsEntry("scope", List.of("test_scope"));
    }
}
