// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.apptest.Refusals.failedWith;
import static org.veridger.apptest.Refusals.refusal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.history.Change;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.TestScopeResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.testing.TestOwners;

/**
 * The test scope of an issue or a task (its selectors and the cases they pick from the milestone), Anti-Gaming hard
 * refusals on dropping or disabling unmet cases or emptying open scopes, case waivers, and reviewer waiver decisions.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class TestScopeReviewTest {

    private static final String MILESTONE = "15.1.0";

    private static void enable(Scenario s) {
        TestRuns.enable(s, MILESTONE);
    }

    private static String taskIn(Scenario s) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("scoped work")), Scenario.REASON, MILESTONE)).id();
    }

    /** The titles of the cases suite::case1 to {@code count}. */
    private static String[] titles(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> "suite::case" + i).toArray(String[]::new);
    }

    private static void sync(Scenario s, String... titles) {
        TestRuns.sync(s, MILESTONE, titles);
    }

    private static void pass(Scenario s, String... titles) {
        TestRuns.publish(s, MILESTONE, "PASS", titles);
    }

    private static void passAndFail(Scenario s, List<String> passing, List<String> failing) {
        List<ResultInput> results = new ArrayList<>();
        passing.forEach(title -> results.add(TestRuns.result(s, title, "PASS")));
        failing.forEach(title -> results.add(TestRuns.result(s, title, "FAIL")));
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, "linux", results, Scenario.REASON));
    }

    private static TestScopeResult scope(Scenario s, BatchOpInput.TestScope op) {
        return (TestScopeResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(op))
                .results().getFirst();
    }

    private static BatchOpInput.TestScope add(Scenario s, String task, @Nullable String mode, String kind, String pattern) {
        return TestRuns.rule(s, "task", task, mode, kind, pattern);
    }

    /** The operation that takes the case with this title out of the scope of the task. */
    private static BatchOpInput.TestScope exclude(Scenario s, String task, String title) {
        return add(s, task, "EXCLUDE", "CASE", TestRuns.caseId(s, title));
    }

    private static BatchOpInput.TestScope remove(Scenario s, String task, int selectorNo) {
        return new BatchOpInput.TestScope(s.projectId(), "task", task, "remove", null, null, null, null, null, selectorNo,
                Scenario.REASON);
    }

    private static TestWaiverResult waiver(Scenario s, BatchOpInput.TestWaiver op) {
        return (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(op))
                .results().getFirst();
    }

    private static BatchOpInput.TestWaiver request(Scenario s, String caseId, String kind) {
        return new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, caseId, kind, null, null,
                "known failure on the build machine");
    }

    private static BatchOpInput.TestWaiver withdraw(Scenario s, TestWaiverResult asked) {
        return new BatchOpInput.TestWaiver(s.projectId(), "withdraw", null, null, null, null, asked.waiverId(),
                asked.version(), Scenario.REASON);
    }

    private static TransitionResult review(Scenario s, String actor, String entity, String id, long version, String to) {
        return s.bean(ReviewService.class).review(actor,
                new TransitionCommand(Scenario.uuid(), entity, id, version, to, Scenario.REASON, null, null, null));
    }

    private static TestReadService.View view(Scenario s, String view, @Nullable String id) {
        return s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, MILESTONE, view, id, null,
                null, null, null));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8746")
    @Test
    @DisplayName("TCM-APP-06: a selector picks cases of the head for a task of the milestone; a task of no milestone is refused, and a change that takes an unmet case or empties the scope of open work is refused until the case is met")
    void selectorsAndTheirLimits(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two", "b::three");
        String task = taskIn(s);
        String loose = s.newTask("no milestone").id();

        var none = Expect.failure(() -> scope(s, add(s, loose, null, "TAG", "a")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(none).reason()).isEqualTo(ValidationReason.TEST_SCOPE_MILESTONE);

        TestScopeResult first = scope(s, add(s, task, null, "TAG", "a"));
        assertThat(first.selectorNo()).isEqualTo(1);
        assertThat(first.members()).isEqualTo(2);
        assertThat(first.left()).isZero();

        // a::two is not met yet: excluding it would let the task close without it
        var reduced = Expect.failure(() -> scope(s, exclude(s, task, "a::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(reduced).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        pass(s, "a::two");
        TestScopeResult narrowed = scope(s, exclude(s, task, "a::two"));
        assertThat(narrowed.selectorNo()).isEqualTo(2);
        assertThat(narrowed.members()).isEqualTo(1);
        assertThat(narrowed.left()).isEqualTo(1);

        // removing the only include would empty the scope
        var emptied = Expect.failure(() -> scope(s, remove(s, task, 1)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(emptied).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        var stray = Expect.failure(() -> scope(s, new BatchOpInput.TestScope(s.projectId(), "task", task, "remove",
                null, null, null, "CASE", null, 2, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(stray).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);

        TestScopeResult back = scope(s, remove(s, task, 2));
        assertThat(back.members()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE entity = 'TEST_SCOPE' AND entity_id = ?").param(task).query(Long.class).single())
                .isEqualTo(3);

        TestReadService.View read = view(s, "scope", task);
        assertThat(Objects.requireNonNull(read.scope()).selectors()).extracting(TestReadService.SelectorRow::selectorNo)
                .containsExactly(1);
        assertThat(read.gaps()).extracting(TestReadService.GapRow::title).containsExactlyInAnyOrder("a::one",
                "a::two");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7402")
    @Test
    @DisplayName("TCM-APP-07: Anti-Gaming refuses taking an unmet case out of the milestone or emptying an open task scope; a suite that lost the test of a case keeps the case in both; taking out a met case updates the scope automatically, and removed test_plan review entity is rejected")
    void antiGamingProtectsOpenScopeAndUpdatesOnMetUnlink(Scenario s) {
        enable(s);
        sync(s, titles(3));
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "suite"));
        String milestoneId = Objects.requireNonNull(view(s, "catalog", null).milestoneId());

        // the suite no longer has the test of suite::case3: the case stays where it was, without a test
        sync(s, titles(2));
        assertThat(view(s, "scope", task).gaps()).hasSize(3)
                .filteredOn(TestReadService.GapRow::withoutTest).extracting(TestReadService.GapRow::title)
                .containsExactly("suite::case3");
        var blocked = Expect.failure(() -> TestRuns.unlink(s, "suite::case3", milestoneId),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blocked).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(view(s, "scope", task).gaps()).hasSize(3);

        // Even with test_gate=N, taking an unmet case from an open scope is refused with TEST_SCOPE_REDUCED
        TestRuns.attribute(s, "test_gate", "N");
        var scopeReduced = Expect.failure(() -> TestRuns.unlink(s, "suite::case3", milestoneId),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(scopeReduced).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        gate(s);

        // Once every case passes, two of them may leave and the scope shrinks with them; the last one may not
        pass(s, titles(3));
        TestRuns.unlink(s, "suite::case3", milestoneId);
        assertThat(view(s, "scope", task).gaps()).hasSize(2);
        TestRuns.unlink(s, "suite::case2", milestoneId);
        assertThat(view(s, "scope", task).gaps()).hasSize(1);

        var emptyBlocked = Expect.failure(() -> TestRuns.unlink(s, "suite::case1", milestoneId),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(emptyBlocked).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // Removed test_plan entity is rejected on ledger_review
        var badEntity = Expect.failure(() -> review(s, Scenario.REVIEWER, "test_plan", UUID.randomUUID().toString(),
                0L, "PUBLISHED"), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(badEntity).reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8747")
    @Test
    @DisplayName("TCM-APP-08: an author asks for a waiver of a case in the milestone; one request stands at a time, an unknown case is not found, the author cannot decide it, an approved waiver makes the case waived so the scope may drop it, and a request can be taken back or rejected")
    void waivers(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two", "a::three");
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "a"));
        String two = TestRuns.caseId(s, "a::two");
        String three = TestRuns.caseId(s, "a::three");

        TestWaiverResult asked = waiver(s, request(s, two, "FAIL"));
        assertThat(asked.state()).isEqualTo("REQUESTED");
        assertThat(asked.caseId()).isEqualTo(two);
        var twice = Expect.failure(() -> waiver(s, request(s, two, "SKIP")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.TEST_WAIVER_STANDING);
        Expect.fails(() -> waiver(s, request(s, s.code() + "-TC-UNIT-9999", "FAIL")), LookupCode.NOT_FOUND);

        assertThat(view(s, "gaps", null).gaps()).filteredOn(g -> two.equals(g.caseId()))
                .extracting(TestReadService.GapRow::waiverState).containsExactly("REQUESTED");

        s.grant(Scenario.AUTHOR, s.projectId(), "test_review");
        Expect.fails(() -> review(s, Scenario.AUTHOR, "test_waiver", asked.waiverId(), asked.version(), "APPROVED"),
                TransitionCode.SAME_SESSION);
        TransitionResult approved = review(s, Scenario.REVIEWER, "test_waiver", asked.waiverId(), asked.version(),
                "APPROVED");
        assertThat(approved.to()).isEqualTo("APPROVED");
        assertThat(view(s, "scope", task).gaps()).filteredOn(g -> two.equals(g.caseId()))
                .extracting(TestReadService.GapRow::standing).containsExactly("WAIVED");

        // a waived case counts as met, so the scope may let it go
        assertThat(scope(s, exclude(s, task, "a::two")).members()).isEqualTo(2);

        TestWaiverResult other = waiver(s, request(s, three, "NOT_RUN"));
        Expect.fails(() -> waiver(s, new BatchOpInput.TestWaiver(s.projectId(), "withdraw", null, null, null, null,
                other.waiverId(), other.version() + 1, Scenario.REASON)), ConflictCode.VERSION_CONFLICT);
        TestWaiverResult withdrawn = waiver(s, new BatchOpInput.TestWaiver(s.projectId(), "withdraw", null, null, null,
                null, other.waiverId(), other.version(), Scenario.REASON));
        assertThat(withdrawn.state()).isEqualTo("WITHDRAWN");

        TestWaiverResult again = waiver(s, request(s, three, "NOT_RUN"));
        assertThat(review(s, Scenario.REVIEWER, "test_waiver", again.waiverId(), again.version(), "REJECTED").to())
                .isEqualTo("REJECTED");
        assertThat(view(s, "waivers", null).waivers()).extracting(TestReadService.WaiverRow::state)
                .containsExactly("APPROVED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10008")
    @Test
    @DisplayName("a request for a waiver is not taken back without a reason: the call is refused at the reason and the request stays")
    void aWaiverIsNotTakenBackWithoutAReason(Scenario s) {
        enable(s);
        sync(s, "a::one");
        TestWaiverResult asked = waiver(s, request(s, TestRuns.caseId(s, "a::one"), "NOT_RUN"));

        assertThatThrownBy(() -> waiver(s, new BatchOpInput.TestWaiver(s.projectId(), "withdraw", null, null, null, null,
                asked.waiverId(), asked.version(), null)))
                .satisfies(refusal("ops[0].reason", ValidationReason.REQUIRED));

        assertThat(view(s, "waivers", null).waivers()).extracting(TestReadService.WaiverRow::state)
                .containsExactly("REQUESTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7403")
    @Test
    @DisplayName("TCM-APP-09: a waiver survives adding new cases to the milestone, expires when the case is unlinked or disabled, and approving a waiver whose case became inactive is refused with TEST_WAIVER_CASE_INACTIVE")
    void waiverLifecycleAcrossSyncUnlinkAndInactiveCase(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two", "a::three");
        pass(s, "a::one", "a::three");
        String caseTwoId = TestRuns.caseId(s, "a::two");
        TestWaiverResult asked = waiver(s, request(s, caseTwoId, "FAIL"));
        review(s, Scenario.REVIEWER, "test_waiver", asked.waiverId(), asked.version(), "APPROVED");
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).waived()).isEqualTo(1);

        // Adding another case to the milestone keeps the approved waiver intact
        sync(s, "a::one", "a::two", "a::three", "a::four");
        pass(s, "a::four");
        assertThat(view(s, "waivers", null).waivers()).extracting(TestReadService.WaiverRow::state)
                .containsExactly("APPROVED");
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).waived()).isEqualTo(1);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).met()).isEqualTo(3);

        // Unlinking a::two via admin console expires its standing waiver; relinking leaves a::two unmet
        String milestoneId = Objects.requireNonNull(view(s, "catalog", null).milestoneId());
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        console.changeCaseMilestone(TestOwners.OWNER, caseTwoId, milestoneId, true, Scenario.uuid());
        assertThat(view(s, "waivers", null).waivers()).isEmpty();
        assertThat(s.ctx().jdbc().sql("SELECT count(*) FROM test_case_waiver WHERE id = ? AND state = 'EXPIRED'").param(asked.waiverId()).query(Long.class).single()).isEqualTo(1);

        console.changeCaseMilestone(TestOwners.OWNER, caseTwoId, milestoneId, false, Scenario.uuid());
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).waived()).isZero();
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::caseId).containsExactly(caseTwoId);
        assertThat(s.bean(TestStandings.class).of(s.projectId(), milestoneId).get(caseTwoId))
                .isEqualTo(TestStanding.NOT_RUN);

        // If a REQUESTED waiver exists for an unlinked/inactive case, approving it is refused (TEST_WAIVER_CASE_INACTIVE)
        console.changeCaseMilestone(TestOwners.OWNER, caseTwoId, milestoneId, true, Scenario.uuid());
        TestWaiverRepository waivers = s.bean(TestWaiverRepository.class);
        String inactiveWaiver = UUID.randomUUID().toString();
        waivers.insert(new TestWaiverRepository.Waiver(inactiveWaiver, s.projectId(), milestoneId, caseTwoId,
                TestWaiverKind.FAIL, "known failure", TestWaiverState.REQUESTED, Scenario.AUTHOR,
                java.time.Instant.now(), null, null, null, 0));
        var refused = Expect.failure(() -> review(s, Scenario.REVIEWER, "test_waiver", inactiveWaiver, 0, "APPROVED"),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_WAIVER_CASE_INACTIVE);
        assertThat(review(s, Scenario.REVIEWER, "test_waiver", inactiveWaiver, 0, "REJECTED").to())
                .isEqualTo("REJECTED");

        // Relinking and requesting a fresh waiver allows approval again
        console.changeCaseMilestone(TestOwners.OWNER, caseTwoId, milestoneId, false, Scenario.uuid());
        TestWaiverResult again = waiver(s, request(s, caseTwoId, "FAIL"));
        review(s, Scenario.REVIEWER, "test_waiver", again.waiverId(), again.version(), "APPROVED");
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).waived()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7404")
    @Test
    @DisplayName("TCM-APP-10: Anti-Gaming refuses turning off or unlinking an unmet case on a gated active milestone even outside any open scope; a met case or console override succeeds")
    void turningOffOrDroppingAnUnmetCaseIsRefused(Scenario s) {
        enable(s);
        sync(s, titles(10));
        passAndFail(s, IntStream.rangeClosed(1, 8).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case9", "suite::case10"));
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).met()).isEqualTo(8);

        // Disabling unmet suite::case10 is refused even with no open scope
        turningOffCase10IsRefused(s);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(10);

        // Unlinking unmet suite::case9 is refused too
        String milestoneId = Objects.requireNonNull(view(s, "catalog", null).milestoneId());
        var blockedDrop = Expect.failure(() -> TestRuns.unlink(s, "suite::case9", milestoneId),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blockedDrop).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::title)
                .containsExactlyInAnyOrder("suite::case9", "suite::case10");

        // Owner console can unlink unmet suite::case10 cleanly
        s.bean(ConsoleTestService.class).changeCaseMilestone(TestOwners.OWNER, TestRuns.caseId(s, "suite::case10"),
                milestoneId, true, Scenario.uuid());
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(9);

        // A met case (suite::case8) can be unlinked by the author
        TestRuns.unlink(s, "suite::case8", milestoneId);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(8);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10009")
    @Test
    @DisplayName("Turning off the test of a failing case in an open scope is refused (TEST_CASE_UNMET_PROTECTED), also under another name of the test, until the case passes")
    void disablingActiveFailingCaseIsBlocked(Scenario s) {
        enable(s);
        sync(s, titles(10));
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "suite"));
        passAndFail(s, IntStream.rangeClosed(1, 9).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case10"));
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).unmet()).isEqualTo(1);

        // Attempt to silence the failing case in an open scope with a turned off test of another name that carries its number
        List<TestInput> renamedDisabled = new ArrayList<>(TestRuns.tests(s, titles(9)));
        renamedDisabled.add(new TestInput("suite::silencedCase", "UNIT", List.of(TestRuns.caseId(s, "suite::case10")),
                null, null, true));
        var blockedRename = Expect.failure(() -> TestRuns.sync(s, MILESTONE, renamedDisabled),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blockedRename).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).unmet()).isEqualTo(1);

        // Direct disable of failing case is refused with TEST_CASE_UNMET_PROTECTED
        List<TestInput> directOff = turningOffCase10IsRefused(s);

        // Once suite::case10 passes, disabling it succeeds cleanly (scope retains the 9 remaining cases)
        pass(s, "suite::case10");
        TestSyncResult disabledResult = TestRuns.sync(s, MILESTONE, directOff);
        assertThat(disabledResult.milestoneDisabled()).isEqualTo(1);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(9);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).unmet()).isZero();
    }

    private static void gate(Scenario s) {
        TestRuns.attribute(s, "test_gate", "Y");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10010")
    @Test
    @DisplayName("a scope holds as many rules as its cases need: 60 cases named one by one are all in the scope; a number of no case of the project is refused")
    void aScopeNamesManyCases(Scenario s) {
        enable(s);
        sync(s, titles(60));
        String task = taskIn(s);
        List<BatchOpInput> rules = Stream.of(titles(60))
                .<BatchOpInput>map(title -> add(s, task, null, "CASE", TestRuns.caseId(s, title))).toList();
        assertThat(((TestScopeResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), rules).results()
                .getLast()).members()).isEqualTo(60);
        assertThat(Objects.requireNonNull(view(s, "scope", task).scope()).selectors()).hasSize(60);

        String unknown = s.code() + "-TC-UNIT-9999";
        assertThat(Expect.failure(() -> scope(s, add(s, task, null, "CASE", unknown)), LookupCode.NOT_FOUND).args())
                .containsExactly("test_case", unknown);
        assertThat(Objects.requireNonNull(view(s, "scope", task).scope()).selectors()).hasSize(60);
    }

    /** Syncs suite::case1..9 with the test of the unmet suite::case10 turned off, expects the refusal, and returns the tests. */
    private static List<TestInput> turningOffCase10IsRefused(Scenario s) {
        List<TestInput> case10Off = new ArrayList<>(TestRuns.tests(s, titles(9)));
        case10Off.add(TestRuns.test(s, "suite::case10", true));
        var refused = Expect.failure(() -> TestRuns.sync(s, MILESTONE, case10Off), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        return case10Off;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7406")
    @Test
    @DisplayName("After reviewer return, pre-return PASS results do not satisfy Anti-Gaming on EXCLUDE, tag mutation, or unlink")
    void afterReturnPreReturnPassDoesNotSatisfyAntiGaming(Scenario s) {
        enable(s);
        gate(s);
        sync(s, "a::one", "a::two");
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "a"));
        pass(s, "a::one", "a::two");

        // Reviewer returns the task to ACTIVE at a later instant: pre-return PASS results no longer satisfy the scope
        completedThenReturned(s, task);

        // 1) test_scope EXCLUDE of a::two must be refused (TEST_SCOPE_REDUCED)
        var excludeBlocked = Expect.failure(() -> scope(s, exclude(s, task, "a::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(excludeBlocked).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // 2) ledger_test_case_save mutating tags of a::two out of scope must be refused (TEST_SCOPE_REDUCED)
        String caseTwoId = TestRuns.caseId(s, "a::two");
        String milestoneId = Objects.requireNonNull(view(s, "catalog", null).milestoneId());
        var tagBlocked = Expect.failure(() -> s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR,
                new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), caseTwoId, 0L, null, null, null, null, null,
                        null, null, null, null, null, List.of(TestRuns.tag(s, "other")), null, null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(tagBlocked).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // 3) test_case_milestone unlink of a::two under test_gate=Y must be refused (TEST_CASE_UNMET_PROTECTED)
        var unlinkBlocked = Expect.failure(() -> TestRuns.unlink(s, "a::two", milestoneId),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(unlinkBlocked).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        // 4) a sync that turns the test of a::two off must be refused as the unlink is
        var turnedOff = Expect.failure(() -> TestRuns.sync(s, MILESTONE, List.of(TestRuns.test(s, "a::one", false),
                TestRuns.test(s, "a::two", true))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(turnedOff).path()).isEqualTo("tests");
        assertThat(Expect.firstIssue(turnedOff).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(Expect.firstIssue(turnedOff).reasonArgs()).containsExactly(caseTwoId, MILESTONE);

        // Once a::two passes AFTER the return, excluding it is allowed again
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        pass(s, "a::two");
        TestScopeResult allowed = scope(s, exclude(s, task, "a::two"));
        assertThat(allowed.members()).isEqualTo(1);
    }

    /** Completes the task with its author; a minute later the reviewer returns it to work. */
    private static TransitionResult completedThenReturned(Scenario s, String task) {
        TransitionResult completed = s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, s.task(task).version(), "COMPLETED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        null));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TransitionResult returned = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                new TransitionCommand(Scenario.uuid(), "task", task, completed.version(), "ACTIVE", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER), null, null));
        assertThat(returned.to()).isEqualTo("ACTIVE");
        return returned;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7407")
    @Test
    @DisplayName("COMPLETED task test scope remains protected against narrowing before reviewer decision")
    void completedOwnerScopeRemainsProtectedAgainstNarrowing(Scenario s) {
        enable(s);
        gate(s);
        sync(s, "c::one", "c::two");
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "c"));
        passAndFail(s, List.of("c::one"), List.of("c::two"));

        // Complete the task with a test waiver while c::two is FAIL
        TransitionResult completed = s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, s.task(task).version(), "COMPLETED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        "Temporary waiver pending fixture repair"));
        assertThat(completed.to()).isEqualTo("COMPLETED");

        // While COMPLETED (unverified), excluding failing c::two must STILL be refused
        var blocked = Expect.failure(() -> scope(s, exclude(s, task, "c::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blocked).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // After reviewer verifies the task, terminal VERIFIED state is no longer protected
        TransitionResult verified = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                new TransitionCommand(Scenario.uuid(), "task", task, completed.version(), "VERIFIED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER), null, null));
        assertThat(verified.to()).isEqualTo("VERIFIED");
        TestScopeResult afterVerify = scope(s, exclude(s, task, "c::two"));
        assertThat(afterVerify.members()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10011")
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = MilestoneStatus.class, names = {"CLOSED", "ARCHIVED"})
    @DisplayName("a waiver asked for in a milestone that is closed or archived now can be neither decided by a reviewer nor taken back by its author; the waiver and the summary of the milestone stay as they are, and the owner decides it in the console")
    void aWaiverOfAnInactiveMilestoneStays(MilestoneStatus inactive, Scenario s) {
        enable(s);
        sync(s, "w::one", "w::two");
        TestWaiverResult asked = waiver(s, request(s, TestRuns.caseId(s, "w::one"), "NOT_RUN"));
        String milestoneId = asked.milestoneId();
        s.bean(MilestoneService.class).changeStatus(s.projectId(), milestoneId, inactive, true, TestOwners.OWNER);
        TestRunRepository runs = s.bean(TestRunRepository.class);
        TestWaiverRepository waivers = s.bean(TestWaiverRepository.class);
        TestRunRepository.Summary summary = runs.summary(s.projectId(), milestoneId).orElseThrow();
        TestWaiverRepository.Waiver stored = waivers.find(asked.waiverId()).orElseThrow();

        for (String to : List.of("APPROVED", "REJECTED")) {
            assertThatThrownBy(() -> review(s, Scenario.REVIEWER, "test_waiver", asked.waiverId(), asked.version(), to))
                    .satisfies(failedWith(TransitionCode.MILESTONE_NOT_ACTIVE, MILESTONE, inactive.name()));
        }
        assertThatThrownBy(() -> waiver(s, withdraw(s, asked)))
                .satisfies(failedWith(TransitionCode.MILESTONE_NOT_ACTIVE, MILESTONE, inactive.name()));

        assertThat(waivers.find(asked.waiverId())).contains(stored);
        assertThat(runs.summary(s.projectId(), milestoneId)).contains(summary);
        assertThat(s.bean(ConsoleTestService.class).decideWaiver(TestOwners.OWNER, Scenario.uuid(), asked.waiverId(),
                "REJECTED", asked.version(), Scenario.REASON).to()).isEqualTo("REJECTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10012")
    @ParameterizedTest(name = "in a batch: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("an open task whose test scope holds cases does not move to another project, as its scope cannot be emptied; the task, its selectors and its members stay")
    void aTaskWithCasesInItsScopeDoesNotMove(boolean batched, Scenario s) {
        enable(s);
        sync(s, "m::one", "m::two");
        String task = movableTask(s);
        scope(s, add(s, task, null, "TAG", "m"));
        TestRuns.publish(s, MILESTONE, "PASS", "m::one");
        String other = projectForTests(s);
        TestScopeRepository scopes = s.bean(TestScopeRepository.class);
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner("TASK", task);
        List<TestScopeRepository.Selector> selectors = scopes.selectors(owner);

        assertThatThrownBy(() -> move(s, task, other, batched))
                .satisfies(refusal("project_id", ValidationReason.TEST_SCOPE_REDUCED, "1", "2", "0"));

        assertThat(s.task(task).projectId().value()).isEqualTo(s.projectId());
        assertThat(scopes.selectors(owner)).isEqualTo(selectors);
        assertThat(scopes.members(owner)).hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10013")
    @ParameterizedTest(name = "in a batch: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("a task whose selectors pick no case yet moves to another project without them: each selector ends with a history row in the project it left, and the task gets a scope in a milestone of the new project")
    void aTaskWithAnEmptyScopeMovesWithoutItsSelectors(boolean batched, Scenario s) {
        enable(s);
        String task = movableTask(s);
        scope(s, add(s, task, null, "TAG", "m"));
        scope(s, add(s, task, null, "TAG", "n"));
        String other = projectForTests(s);
        TestScopeRepository scopes = s.bean(TestScopeRepository.class);
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner("TASK", task);

        move(s, task, other, batched);

        assertThat(s.task(task).projectId().value()).isEqualTo(other);
        assertThat(scopes.selectors(owner)).isEmpty();
        List<HistoryEntry> ended = s.history(HistoryEntity.TEST_SCOPE, task).stream().skip(2).toList();
        assertThat(ended).extracting(HistoryEntry::projectId).containsExactly(s.projectId(), s.projectId());
        assertThat(ended).extracting(row -> s.changes(Objects.requireNonNull(row.id())).entries().get("selector"))
                .containsExactly(new Change("#1 INCLUDE TAG M", null), new Change("#2 INCLUDE TAG N", null));

        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(other, "next", null);
        String next = milestones.list(other, true).getFirst().id();
        milestones.changeItemLink(other, next, HistoryEntity.TASK, task, true);
        TestScopeResult scoped = scope(s, new BatchOpInput.TestScope(other, "task", task, "add", null, null, null, "KIND",
                "UNIT", null, Scenario.REASON));
        assertThat(scoped.milestoneId()).isEqualTo(next);
        assertThat(scoped.selectorNo()).isEqualTo(1);
    }

    /** A task in the milestone whose id names no project, so that it can move. */
    private static String movableTask(Scenario s) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task",
                s.code() + ":MOVED", 0L, Fields.of(s.taskFields("moved work")), Scenario.REASON, MILESTONE)).id();
    }

    /** Another project with test cases, in which the author may write tasks and test scopes. */
    private static String projectForTests(Scenario s) {
        String other = s.otherProject();
        TestRuns.attributeOf(s, other, "test_cases", "Y");
        s.grant(Scenario.AUTHOR, other, "task", "test_scope");
        return other;
    }

    private static void move(Scenario s, String task, String target, boolean batched) {
        long version = s.task(task).version();
        if (batched) {
            s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.Save("task",
                    Fields.of("project_id", target), Scenario.REASON, task, version)));
        } else {
            s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("task", task, version, Map.of("project_id", target)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10014")
    @Test
    @DisplayName("A returned task moved to CANCELLED keeps its scope protected, so cancelling, narrowing and reopening cannot drop a case that was not run again after the return")
    void aCancelledTaskCannotNarrowItsScopeOnTheWayBackToWork(Scenario s) {
        enable(s);
        gate(s);
        sync(s, "r::one", "r::two");
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "r"));
        pass(s, "r::one", "r::two");

        TransitionResult returned = completedThenReturned(s, task);
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TransitionResult cancelled = s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, returned.version(), "CANCELLED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null, null));
        assertThat(cancelled.to()).isEqualTo("CANCELLED");

        var excluded = Expect.failure(() -> scope(s, exclude(s, task, "r::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(excluded).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        assertThat(view(s, "scope", task).gaps()).extracting(TestReadService.GapRow::title)
                .containsExactlyInAnyOrder("r::one", "r::two");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10015")
    @Test
    @DisplayName("An issue set to NOT_AN_ISSUE or MERGED keeps its scope protected, because the author can reopen it")
    void anIssueClosedByItsAuthorKeepsItsScopeProtected(Scenario s) {
        enable(s);
        gate(s);
        sync(s, "n::one", "n::two");
        String issue = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null,
                0L, Fields.of(s.issueFields("scoped issue")), Scenario.REASON, MILESTONE)).id();
        scope(s, TestRuns.rule(s, "issue", issue, null, "TAG", "n"));
        pass(s, "n::one");

        TransitionResult closed = s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "issue", issue, s.issue(issue).version(), "NOT_AN_ISSUE",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        null));
        assertThat(closed.to()).isEqualTo("NOT_AN_ISSUE");

        var excluded = Expect.failure(() -> scope(s, TestRuns.rule(s, "issue", issue, "EXCLUDE", "CASE",
                TestRuns.caseId(s, "n::two"))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(excluded).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
    }
}
