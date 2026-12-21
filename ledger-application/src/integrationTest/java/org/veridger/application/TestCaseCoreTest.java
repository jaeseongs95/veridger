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
 * Test cases of a project: syncing automated cases into the project catalog and milestone links (idempotency, renames,
 * Anti-Gaming hard refusals, and unlink/relink linked_seq guards) and runs written inline (results, replays, and
 * standings).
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
        return new CaseInput("UNIT", key, key, "Verify " + key, null, null, null, null, "junit", null, null, null);
    }

    private static CaseInput off(String key) {
        return new CaseInput("UNIT", key, key, "Verify " + key, null, null, null, null, "junit", null, null, true);
    }

    private static List<CaseInput> keys(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> tc("suite::case" + i)).toList();
    }

    private static TestSyncResult sync(Scenario s, List<CaseInput> cases, RenameInput... renames) {
        return sync(s, false, cases, renames);
    }

    private static TestSyncResult sync(Scenario s, boolean unlinkMissing, List<CaseInput> cases, RenameInput... renames) {
        return tests(s).sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null,
                MILESTONE, null, null, unlinkMissing, cases, List.of(renames), "commit abc", Scenario.REASON));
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
    @DisplayName("TCM-APP-01: a project without test cases refuses a sync; the first sync populates the catalog with <CODE>-TC-<KIND>-<NNNN> ids and milestone links, and the same manifest again adds no duplicates")
    void firstSyncAndReplay(Scenario s) {
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync");
        Expect.fails(() -> sync(s, keys(2)), TransitionCode.TESTS_DISABLED);
        enable(s);

        TestSyncResult first = sync(s, List.of(tc("b::two"), tc("a::one"), off("c::three")));
        assertThat(first.totalCases()).isEqualTo(3);
        assertThat(first.newCases()).isEqualTo(3);
        assertThat(first.updatedCases()).isZero();
        assertThat(first.linked()).isEqualTo(3);
        assertThat(first.unlinked()).isZero();
        assertThat(first.disabled()).isEqualTo(1);
        assertThat(first.milestoneIds()).hasSize(1);
        assertThat(first.historyId()).isNotNull();
        assertThat(s.count("SELECT COUNT(*) FROM test_case WHERE project_id = ?", s.projectId())).isEqualTo(3);
        assertThat(s.count("SELECT COUNT(*) FROM test_case WHERE project_id = ? AND id = ?", s.projectId(),
                s.code() + "-TC-UNIT-0001")).isEqualTo(1);
        assertThat(s.count("SELECT COUNT(*) FROM test_case_milestone WHERE project_id = ?", s.projectId()))
                .isEqualTo(3);

        // the same cases in another order create no new cases or links
        TestSyncResult again = sync(s, List.of(off("c::three"), tc("a::one"), tc("b::two")));
        assertThat(again.totalCases()).isEqualTo(3);
        assertThat(again.newCases()).isZero();
        assertThat(again.updatedCases()).isZero();
        assertThat(again.linked()).isZero();
        assertThat(again.unlinked()).isZero();
        // c::three was disabled by the first sync already: this sync disables no link
        assertThat(again.disabled()).isZero();
        assertThat(s.count("SELECT COUNT(*) FROM test_case WHERE project_id = ?", s.projectId())).isEqualTo(3);
        assertThat(s.count("SELECT COUNT(*) FROM test_case_milestone WHERE project_id = ?", s.projectId()))
                .isEqualTo(3);
    }

    @Test
    @DisplayName("TCM-APP-02: sync records new cases, links, unlinks, disabled state, and rename aliases while refusing unmet disables, duplicate refs, bad rename targets, and ledger ids")
    void differencesAndRenames(Scenario s) {
        enable(s);
        List<CaseInput> base = new ArrayList<>(keys(20));
        base.add(tc("old::name"));
        sync(s, base);

        // Disabling an unmet case on a gated active milestone is refused immediately by Anti-Gaming
        List<CaseInput> unmetOff = new ArrayList<>(base);
        unmetOff.set(1, off("suite::case2"));
        var blockedOff = Expect.failure(() -> sync(s, unmetOff), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blockedOff).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        // Once case1 and case20 are met, disabling case1, unlinking case20, and renaming old::name -> new::name succeed
        run(s, null, pass("suite::case1"), pass("suite::case20"));
        // the message of an inline result carries no ledger id, as the message of a file of results does not
        run(s, "rk-message", new ResultInput(null, "suite::case3", "FAIL", null, null, null,
                "broke while " + s.code() + "-I-0001 was open"));
        assertThat(s.ctx().jdbc().sql("SELECT r.message FROM test_result r JOIN test_run u ON u.id = r.run_id "
                + "WHERE u.project_id = ? AND u.run_key = ?").params(s.projectId(), "rk-message").query(String.class)
                .single()).isEqualTo("broke while [id] was open");
        List<CaseInput> next = new ArrayList<>(keys(19));
        next.add(tc("new::name"));
        next.add(tc("suite::extra"));
        next.set(0, off("suite::case1"));
        TestSyncResult r = sync(s, true, next, new RenameInput("old::name", "new::name"));
        assertThat(r.totalCases()).isEqualTo(21);
        assertThat(r.newCases()).isEqualTo(2);
        assertThat(r.linked()).isEqualTo(2);
        assertThat(r.unlinked()).isEqualTo(2);
        assertThat(r.renamed()).isEqualTo(1);
        assertThat(r.disabled()).isEqualTo(1);
        assertThat(s.count("SELECT COUNT(*) FROM test_case_alias WHERE project_id = ?", s.projectId())).isEqualTo(1);

        var twice = Expect.failure(() -> sync(s, List.of(tc("x::1"), tc("x::1"))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.TEST_KEY_TWICE);
        var missing = Expect.failure(() -> sync(s, List.of(tc("x::1")), new RenameInput("x::0", "x::2")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(missing).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
        var ledgerId = Expect.failure(() -> sync(s, List.of(tc(s.code() + "-T-0001"))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(ledgerId).reason()).isEqualTo(ValidationReason.TEST_KEY_LEDGER_ID);
    }

    @Test
    @DisplayName("TCM-APP-03: Anti-Gaming refuses unlinking or disabling unmet cases on a gated active milestone; met cases can be unlinked and relinking them resets their standing via linked_seq")
    void antiGamingUnlinkAndRelink(Scenario s) {
        enable(s);
        sync(s, keys(20));

        // Dropping unmet cases via unlinkMissing=true is refused without changing milestone links
        List<CaseInput> cut = new ArrayList<>(keys(18));
        cut.set(0, off("suite::case1"));
        var blocked = Expect.failure(() -> sync(s, true, cut), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blocked).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(s.count("SELECT COUNT(*) FROM test_case_milestone WHERE project_id = ?", s.projectId()))
                .isEqualTo(20);

        // Passing all 20 cases lets 2 met cases be unlinked with unlinkMissing=true
        run(s, null, keys(20).stream().map(c -> pass(c.testRef())).toArray(ResultInput[]::new));
        TestSyncResult small = sync(s, true, keys(18));
        assertThat(small.unlinked()).isEqualTo(2);
        assertThat(small.linked()).isZero();
        assertThat(s.count("SELECT COUNT(*) FROM test_case_milestone WHERE project_id = ?", s.projectId()))
                .isEqualTo(18);

        // Syncing all 20 cases again re-links the 2 existing cases (newCases=0) with a fresh linked_seq (NOT_RUN)
        TestSyncResult back = sync(s, keys(20));
        assertThat(back.linked()).isEqualTo(2);
        assertThat(back.newCases()).isZero();
        assertThat(back.totalCases()).isEqualTo(20);
        assertThat(s.count("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = ? AND pass_count = 18 "
                + "AND not_run_count = 2", s.projectId())).isEqualTo(1);
    }

    @Test
    @DisplayName("TCM-APP-04: a run requires linked cases on the milestone; adding another case preserves prior passes on existing cases while the new case starts not run")
    void runsCountTowardTheMilestone(Scenario s) {
        enable(s);
        var none = Expect.failure(() -> run(s, null, pass("a::one")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(none).reason()).isEqualTo(ValidationReason.TEST_MILESTONE_EMPTY);

        sync(s, List.of(tc("a::one"), tc("b::two"), tc("c::three")));
        TestResultsResult r = run(s, null, pass("a::one"), fail("b::two"));
        assertThat(r.runId()).isEqualTo(s.code() + "-TR-0001");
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

        // linking a 4th case preserves passes on existing cases while the newly linked case starts not run
        sync(s, List.of(tc("a::one"), tc("b::two"), tc("c::three"), tc("d::four")));
        assertThat(s.count("SELECT COUNT(*) FROM test_ms_summary WHERE project_id = ? AND member_count = 4 "
                + "AND pass_count = 3 AND not_run_count = 1", s.projectId())).isEqualTo(1);
        TestResultsResult after = run(s, null, pass("d::four"));
        assertThat(after.members()).isEqualTo(4);
        assertThat(after.met()).isEqualTo(4);
        assertThat(after.unmet()).isZero();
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
        assertThat(Expect.firstIssue(outside).reason()).isEqualTo(ValidationReason.TEST_CASE_NOT_IN_MILESTONE);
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
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null,
                List.of(tc("a::one"), tc("b::two")), List.of(), "commit legacy", Scenario.REASON)),
                TrustCode.SESSION_NOT_GRANTED);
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
