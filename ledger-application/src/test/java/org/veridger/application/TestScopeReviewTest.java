// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncCommand.RenameInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.WriteResult.TestScopeResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.testing.TestOwners;

/**
 * The test scope of an issue or a task (its selectors and the cases they pick from the head of the plan), the hold on a
 * revision that takes cases from open work, the waivers of cases, and the decisions of a reviewer on both.
 */
@LedgerServiceTest
class TestScopeReviewTest {

    private static final String MILESTONE = "15.1.0";

    private static void enable(Scenario s) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        s.ensureMilestone(MILESTONE);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
        s.grant(Scenario.REVIEWER, s.projectId(), "test_review");
    }

    private static String taskIn(Scenario s, String milestone) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("scoped work")), Scenario.REASON, milestone)).id();
    }

    private static CaseInput tc(String key) {
        return new CaseInput(key, "junit", null, null, null, null);
    }

    private static List<CaseInput> keys(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> tc("suite::case" + i)).toList();
    }

    private static TestSyncResult sync(Scenario s, List<CaseInput> cases) {
        return s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, cases, List.of(), "commit abc", Scenario.REASON));
    }

    private static void pass(Scenario s, String... keys) {
        List<ResultInput> results = List.of(keys).stream()
                .map(k -> new ResultInput(null, k, "PASS", null, null, 5L, null)).toList();
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, "linux", results, Scenario.REASON));
    }

    private static void passAndFail(Scenario s, List<String> passing, List<String> failing) {
        List<ResultInput> results = new ArrayList<>();
        passing.forEach(k -> results.add(new ResultInput(null, k, "PASS", null, null, 5L, null)));
        failing.forEach(k -> results.add(new ResultInput(null, k, "FAIL", null, null, 5L, "expected 1 but was 2")));
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, "linux", results, Scenario.REASON));
    }

    private static TestScopeResult scope(Scenario s, String task, BatchOpInput.TestScope op) {
        return (TestScopeResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(op))
                .results().get(0);
    }

    private static BatchOpInput.TestScope add(Scenario s, String task, String mode, String kind, String pattern) {
        return new BatchOpInput.TestScope(s.projectId(), "task", task, "add", null, null, mode, kind, pattern, null,
                Scenario.REASON);
    }

    private static BatchOpInput.TestScope remove(Scenario s, String task, int selectorNo) {
        return new BatchOpInput.TestScope(s.projectId(), "task", task, "remove", null, null, null, null, null, selectorNo,
                Scenario.REASON);
    }

    private static TestWaiverResult waiver(Scenario s, BatchOpInput.TestWaiver op) {
        return (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(op))
                .results().get(0);
    }

    private static BatchOpInput.TestWaiver request(Scenario s, String key, String kind) {
        return new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, key, kind, null, null,
                "known failure on the build machine");
    }

    private static TransitionResult review(Scenario s, String actor, String entity, String id, long version, String to) {
        return s.bean(ReviewService.class).review(actor,
                new TransitionCommand(Scenario.uuid(), entity, id, version, to, Scenario.REASON, null, null, null));
    }

    private static long headVersion(Scenario s) {
        return s.count("SELECT h.version FROM test_plan_head h JOIN milestone m ON m.id = h.milestone_id "
                + "WHERE h.project_id = ? AND m.name = ?", s.projectId(), MILESTONE);
    }

    private static TestReadService.View view(Scenario s, String view, String id) {
        return s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, MILESTONE, view, id, null,
                null, null, null));
    }

    @Test
    @DisplayName("TCM-APP-06: a selector picks cases of the head for a task of the milestone; a task of no milestone is refused, and a change that takes an unmet case or empties the scope of open work is refused until the case is met")
    void selectorsAndTheirLimits(Scenario s) {
        enable(s);
        sync(s, List.of(tc("a::one"), tc("a::two"), tc("b::three")));
        String task = taskIn(s, MILESTONE);
        String loose = s.newTask("no milestone").id();

        var none = Expect.failure(() -> scope(s, loose, add(s, loose, null, "PREFIX", "a::")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(none).reason()).isEqualTo(ValidationReason.TEST_SCOPE_MILESTONE);

        TestScopeResult first = scope(s, task, add(s, task, null, "PREFIX", "a::"));
        assertThat(first.selectorNo()).isEqualTo(1);
        assertThat(first.members()).isEqualTo(2);
        assertThat(first.left()).isZero();

        // a::two is not met yet: excluding it would let the task close without it
        var reduced = Expect.failure(() -> scope(s, task, add(s, task, "EXCLUDE", "KEY", "a::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(reduced).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        pass(s, "a::two");
        TestScopeResult narrowed = scope(s, task, add(s, task, "EXCLUDE", "KEY", "a::two"));
        assertThat(narrowed.selectorNo()).isEqualTo(2);
        assertThat(narrowed.members()).isEqualTo(1);
        assertThat(narrowed.left()).isEqualTo(1);

        // removing the only include would empty the scope
        var emptied = Expect.failure(() -> scope(s, task, remove(s, task, 1)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(emptied).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        var stray = Expect.failure(() -> scope(s, task, new BatchOpInput.TestScope(s.projectId(), "task", task, "remove",
                null, null, null, "KEY", null, 2, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(stray).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);

        TestScopeResult back = scope(s, task, remove(s, task, 2));
        assertThat(back.members()).isEqualTo(2);
        assertThat(s.count("SELECT COUNT(*) FROM history WHERE entity = 'TEST_SCOPE' AND entity_id = ?", task))
                .isEqualTo(3);

        TestReadService.View read = view(s, "scope", task);
        assertThat(read.scope().selectors()).extracting(TestReadService.SelectorRow::selectorNo).containsExactly(1);
        assertThat(read.gaps()).extracting(TestReadService.GapRow::key).containsExactlyInAnyOrder("a::one", "a::two");
    }

    @Test
    @DisplayName("TCM-APP-07: a revision that takes a case from the scope of open work is held; a reviewer from another session publishes it and the scope follows the head, abandons another, and a held revision whose parent is no longer the head is stale")
    void heldForScopeAndReviewed(Scenario s) {
        enable(s);
        TestSyncResult first = sync(s, keys(20));
        String task = taskIn(s, MILESTONE);
        scope(s, task, add(s, task, null, "PREFIX", "suite::case"));

        List<CaseInput> less = new ArrayList<>(keys(20));
        less.remove(4);
        TestSyncResult held = sync(s, less);
        assertThat(held.state()).isEqualTo("HELD");
        assertThat(held.heldReason()).contains("scope");
        assertThat(held.headRevisionId()).isEqualTo(first.revisionId());

        List<CaseInput> other = new ArrayList<>(keys(20));
        other.remove(6);
        TestSyncResult second = sync(s, other);
        assertThat(second.state()).isEqualTo("HELD");

        s.grant(Scenario.AUTHOR, s.projectId(), "test_review");
        Expect.failure(() -> review(s, Scenario.AUTHOR, "test_plan", held.revisionId(), headVersion(s), "PUBLISHED"),
                TransitionCode.SAME_SESSION);
        Expect.failure(() -> review(s, Scenario.REVIEWER, "test_plan", held.revisionId(), headVersion(s), "APPROVED"),
                TransitionCode.TRANSITION_INVALID);
        Expect.failure(() -> review(s, Scenario.REVIEWER, "test_plan", held.revisionId(), headVersion(s) + 1, "PUBLISHED"),
                ConflictCode.VERSION_CONFLICT);

        TransitionResult published = review(s, Scenario.REVIEWER, "test_plan", held.revisionId(), headVersion(s),
                "PUBLISHED");
        assertThat(published.to()).isEqualTo("PUBLISHED");
        assertThat(view(s, "scope", task).gaps()).hasSize(19);

        var stale = Expect.failure(() -> review(s, Scenario.REVIEWER, "test_plan", second.revisionId(), headVersion(s),
                "PUBLISHED"), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(stale).reason()).isEqualTo(ValidationReason.TEST_PLAN_STALE);
        assertThat(review(s, Scenario.REVIEWER, "test_plan", second.revisionId(), headVersion(s), "ABANDONED").to())
                .isEqualTo("ABANDONED");
        var done = Expect.failure(() -> review(s, Scenario.REVIEWER, "test_plan", second.revisionId(), headVersion(s),
                "PUBLISHED"), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(done).reason()).isEqualTo(ValidationReason.TEST_PLAN_NOT_HELD);
    }

    @Test
    @DisplayName("TCM-APP-08: an author asks for a waiver of a case of the head; one request stands at a time, an unknown case is not found, the author cannot decide it, an approved waiver makes the case waived so the scope may drop it, and a request can be taken back or rejected")
    void waivers(Scenario s) {
        enable(s);
        sync(s, List.of(tc("a::one"), tc("a::two"), tc("a::three")));
        String task = taskIn(s, MILESTONE);
        scope(s, task, add(s, task, null, "PREFIX", "a::"));

        TestWaiverResult asked = waiver(s, request(s, "a::two", "FAIL"));
        assertThat(asked.state()).isEqualTo("REQUESTED");
        assertThat(asked.caseId()).isNotNull();
        var twice = Expect.failure(() -> waiver(s, request(s, "a::two", "SKIP")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.TEST_WAIVER_STANDING);
        Expect.failure(() -> waiver(s, request(s, "z::none", "FAIL")), LookupCode.NOT_FOUND);

        assertThat(view(s, "gaps", null).gaps()).filteredOn(g -> "a::two".equals(g.key()))
                .extracting(TestReadService.GapRow::waiverState).containsExactly("REQUESTED");

        s.grant(Scenario.AUTHOR, s.projectId(), "test_review");
        Expect.failure(() -> review(s, Scenario.AUTHOR, "test_waiver", asked.waiverId(), asked.version(), "APPROVED"),
                TransitionCode.SAME_SESSION);
        TransitionResult approved = review(s, Scenario.REVIEWER, "test_waiver", asked.waiverId(), asked.version(),
                "APPROVED");
        assertThat(approved.to()).isEqualTo("APPROVED");
        assertThat(view(s, "scope", task).gaps()).filteredOn(g -> "a::two".equals(g.key()))
                .extracting(TestReadService.GapRow::standing).containsExactly("WAIVED");

        // a waived case counts as met, so the scope may let it go
        assertThat(scope(s, task, add(s, task, "EXCLUDE", "KEY", "a::two")).members()).isEqualTo(2);

        TestWaiverResult other = waiver(s, request(s, "a::three", "NOT_RUN"));
        Expect.failure(() -> waiver(s, new BatchOpInput.TestWaiver(s.projectId(), "withdraw", null, null, null, null, null,
                other.waiverId(), other.version() + 1, Scenario.REASON)), ConflictCode.VERSION_CONFLICT);
        TestWaiverResult withdrawn = waiver(s, new BatchOpInput.TestWaiver(s.projectId(), "withdraw", null, null, null,
                null, null, other.waiverId(), other.version(), Scenario.REASON));
        assertThat(withdrawn.state()).isEqualTo("WITHDRAWN");

        TestWaiverResult again = waiver(s, request(s, "a::three", "NOT_RUN"));
        assertThat(review(s, Scenario.REVIEWER, "test_waiver", again.waiverId(), again.version(), "REJECTED").to())
                .isEqualTo("REJECTED");
        assertThat(view(s, "waivers", null).waivers()).extracting(TestReadService.WaiverRow::state)
                .containsExactly("APPROVED");
    }

    @Test
    @DisplayName("TCM-APP-09: a waiver holds for the plan revision it was asked on: the same plan synced again keeps it, a new revision ends it (EXPIRED) so the failing case is unmet again, a waiver asked on an earlier revision is not approved (TEST_WAIVER_STALE), and an approved waiver of an earlier revision never counts")
    void aWaiverHoldsForItsRevisionOnly(Scenario s) {
        enable(s);
        List<CaseInput> three = List.of(tc("a::one"), tc("a::two"), tc("a::three"));
        String first = sync(s, three).revisionId();
        pass(s, "a::one", "a::three");
        TestWaiverResult asked = waiver(s, request(s, "a::two", "FAIL"));
        review(s, Scenario.REVIEWER, "test_waiver", asked.waiverId(), asked.version(), "APPROVED");
        assertThat(view(s, "revision", null).tally().waived()).isEqualTo(1);

        // the same manifest again is the same revision: the waiver stays
        assertThat(sync(s, three).revisionId()).isEqualTo(first);
        assertThat(view(s, "waivers", null).waivers()).extracting(TestReadService.WaiverRow::state)
                .containsExactly("APPROVED");

        List<CaseInput> four = new ArrayList<>(three);
        four.add(tc("a::four"));
        String second = sync(s, four).revisionId();
        assertThat(second).isNotEqualTo(first);
        pass(s, "a::one", "a::three", "a::four");
        assertThat(view(s, "waivers", null).waivers()).isEmpty();
        assertThat(s.count("SELECT count(*) FROM test_case_waiver WHERE id = ? AND state = 'EXPIRED' "
                + "AND decide_reason = 'the plan has a new revision'", asked.waiverId())).isEqualTo(1);
        var tally = view(s, "revision", null).tally();
        assertThat(tally.members()).isEqualTo(4);
        assertThat(tally.met()).isEqualTo(3);
        assertThat(tally.waived()).isZero();
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::key).containsExactly("a::two");

        // rows left on the earlier revision (as a race could leave them) are neither approved nor counted
        String milestoneId = view(s, "revision", null).milestoneId();
        String caseId = view(s, "gaps", null).gaps().get(0).caseId();
        TestWaiverRepository waivers = s.bean(TestWaiverRepository.class);
        String stale = UUID.randomUUID().toString();
        waivers.insert(new TestWaiverRepository.Waiver(stale, s.projectId(), milestoneId, caseId, first, TestWaiverKind.FAIL,
                "known failure", TestWaiverState.REQUESTED, Scenario.AUTHOR, java.time.Instant.now(), null, null, null, 0));
        var refused = Expect.failure(() -> review(s, Scenario.REVIEWER, "test_waiver", stale, 0, "APPROVED"),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_WAIVER_STALE);
        assertThat(review(s, Scenario.REVIEWER, "test_waiver", stale, 0, "REJECTED").to()).isEqualTo("REJECTED");
        String staleApproved = UUID.randomUUID().toString();
        waivers.insert(new TestWaiverRepository.Waiver(staleApproved, s.projectId(), milestoneId, caseId,
                first, TestWaiverKind.FAIL, "known failure", TestWaiverState.REQUESTED, Scenario.AUTHOR,
                java.time.Instant.now(), null, null, null, 0));
        assertThat(waivers.decide(staleApproved, 0, TestWaiverState.APPROVED, Scenario.REVIEWER,
                java.time.Instant.now(), "approved on earlier plan revision")).isTrue();
        assertThat(s.count("SELECT count(*) FROM test_case_waiver WHERE id = ? AND state = 'APPROVED' AND plan_rev_id = ?",
                staleApproved, first)).isEqualTo(1);
        passAndFail(s, List.of("a::one"), List.of("a::two"));
        assertThat(view(s, "revision", null).tally().waived()).isZero();
        // Exercise TestStandings.of Java evaluation path directly so an approved waiver on an earlier plan_rev_id
        // never converts a failing case on the current head into WAIVED
        TestStandings standings = s.bean(TestStandings.class);
        assertThat(standings.of(s.projectId(), milestoneId).get(caseId)).isEqualTo(TestStanding.FAIL);
        assertThat(standings.refreshSummary(s.projectId(), milestoneId).waived()).isZero();

        // the next revision ends that row too; asked again there, a waiver is approved and counts
        four.add(tc("a::five"));
        sync(s, four);
        assertThat(view(s, "waivers", null).waivers()).isEmpty();
        TestWaiverResult again = waiver(s, new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null,
                "a::two", "FAIL", null, null, "known failure on the build machine"));
        review(s, Scenario.REVIEWER, "test_waiver", again.waiverId(), again.version(), "APPROVED");
        assertThat(view(s, "revision", null).tally().waived()).isEqualTo(1);
    }

    @Test
    @DisplayName("TCM-APP-10: a case turned off in the source, or a removed case that is not met at the head, waits for a reviewer even under the removal limit and outside any open scope, so a failing case cannot leave the milestone unreviewed; a removed case that is met still publishes")
    void turningOffOrDroppingAnUnmetCaseIsReviewed(Scenario s) {
        enable(s);
        String first = sync(s, keys(10)).revisionId();
        passAndFail(s, IntStream.rangeClosed(1, 8).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case9", "suite::case10"));
        assertThat(view(s, "revision", null).tally().met()).isEqualTo(8);

        // one case of ten is under the limit, and no open issue or task holds it: still held
        List<CaseInput> off = new ArrayList<>(keys(9));
        off.add(new CaseInput("suite::case10", "junit", null, null, null, true));
        TestSyncResult held = sync(s, off);
        assertThat(held.state()).isEqualTo("HELD");
        assertThat(held.heldReason()).isEqualTo("turns off 1 case in the source");
        assertThat(held.headRevisionId()).isEqualTo(first);
        assertThat(view(s, "revision", null).tally().members()).isEqualTo(10);

        s.grant(Scenario.AUTHOR, s.projectId(), "test_review");
        review(s, Scenario.REVIEWER, "test_plan", held.revisionId(), headVersion(s), "PUBLISHED");
        assertThat(view(s, "revision", null).tally().members()).isEqualTo(9);
        // only results published for the new head count
        passAndFail(s, IntStream.rangeClosed(1, 8).mapToObj(i -> "suite::case" + i).toList(), List.of("suite::case9"));
        assertThat(view(s, "revision", null).tally().met()).isEqualTo(8);

        // dropping the other failing case from the manifest is held too, and the head still counts it
        List<CaseInput> dropFailing = new ArrayList<>(off);
        dropFailing.remove(8);
        TestSyncResult dropped = sync(s, dropFailing);
        assertThat(dropped.state()).isEqualTo("HELD");
        assertThat(dropped.heldReason()).isEqualTo("removes 1 case not met at the head");
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::key).containsExactly("suite::case9");

        // a met case leaves without a reviewer
        List<CaseInput> dropPassing = new ArrayList<>(off);
        dropPassing.remove(7);
        TestSyncResult published = sync(s, dropPassing);
        assertThat(published.state()).isEqualTo("PUBLISHED");
        assertThat(published.headRevisionId()).isEqualTo(published.revisionId());
        assertThat(view(s, "revision", null).tally().members()).isEqualTo(8);
    }

    @Test
    @DisplayName("Renaming an active failing case to a new key with disabled=true is HELD for review and keeps unmet count at 1")
    void renamingActiveFailingCaseToDisabledIsHeld(Scenario s) {
        enable(s);
        // 10 cases so removing/disabling 1 case stays under the 10% removal limit (limit = 1) and must still be HELD via newlyOff
        TestSyncResult first = sync(s, keys(10));
        assertThat(first.state()).isEqualTo("PUBLISHED");
        passAndFail(s, IntStream.rangeClosed(1, 9).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case10"));
        assertThat(view(s, "revision", null).tally().unmet()).isEqualTo(1);

        // Attempt to silence the failing case by renaming it to a new key marked disabled=true
        List<CaseInput> renamedDisabled = new ArrayList<>(keys(9));
        renamedDisabled.add(new CaseInput("suite::silencedCase", "junit", null, null, null, true));
        TestSyncResult held = s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE,
                renamedDisabled,
                List.of(new RenameInput("suite::case10", "suite::silencedCase")),
                "commit rename-disable", Scenario.REASON));
        assertThat(held.state()).isEqualTo("HELD");
        assertThat(held.heldReason()).isEqualTo("turns off 1 case in the source");
        assertThat(held.headRevisionId()).isEqualTo(first.revisionId());
        assertThat(view(s, "revision", null).tally().unmet()).isEqualTo(1);

        // Once a reviewer explicitly publishes the held revision, the disabled case leaves active members (9, not 10)
        // and renaming an already-disabled case stays disabled without holding
        review(s, Scenario.REVIEWER, "test_plan", held.revisionId(), headVersion(s), "PUBLISHED");
        assertThat(view(s, "revision", null).tally().members()).isEqualTo(9);
        passAndFail(s, IntStream.rangeClosed(1, 9).mapToObj(i -> "suite::case" + i).toList(), List.of());
        assertThat(view(s, "revision", null).tally().unmet()).isZero();
        List<CaseInput> renamedAgain = new ArrayList<>(keys(9));
        renamedAgain.add(new CaseInput("suite::stillDisabled", "junit", null, null, null, true));
        TestSyncResult stillDisabled = s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE,
                renamedAgain,
                List.of(new RenameInput("suite::silencedCase", "suite::stillDisabled")),
                "commit rename-already-disabled", Scenario.REASON));
        assertThat(stillDisabled.state()).isEqualTo("PUBLISHED");
        assertThat(stillDisabled.heldReason()).isNull();
    }

    @Test
    @DisplayName("Many-to-one renames sharing the same target key are rejected with VALIDATION_FAILED (LISTED_TWICE) before database write")
    void duplicateRenameTargetIsRejectedWithValidationFailed(Scenario s) {
        enable(s);
        TestSyncResult first = sync(s, keys(10));
        assertThat(first.state()).isEqualTo("PUBLISHED");

        List<CaseInput> mergedManifest = new ArrayList<>(keys(8));
        mergedManifest.add(new CaseInput("suite::merged", "junit", null, null, null, false));
        assertThatThrownBy(() -> s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE,
                mergedManifest,
                List.of(new RenameInput("suite::case9", "suite::merged"),
                        new RenameInput("suite::case10", "suite::merged")),
                "commit duplicate-to", Scenario.REASON)))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.code()).isEqualTo(ValidationCode.VALIDATION_FAILED);
                    assertThat(e.issues().getFirst().path()).isEqualTo("renames[1].to");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.LISTED_TWICE);
                });

        // Plan head remains unchanged at the original 10-case revision
        assertThat(view(s, "revision", null).tally().members()).isEqualTo(10);
    }
}
