// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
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
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncCommand.RenameInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.TestScopeResult;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverKind;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.testing.TestOwners;

/**
 * The test scope of an issue or a task (its selectors and the cases they pick from the milestone), Anti-Gaming hard
 * refusals on dropping or disabling unmet cases or emptying open scopes, case waivers, and reviewer waiver decisions.
 */
@LedgerServiceTest
class TestScopeReviewTest {

    private static final String MILESTONE = "15.1.0";

    private static void enable(Scenario s) {
        switchOn(s, "test_cases");
        s.ensureMilestone(MILESTONE);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
        s.grant(Scenario.REVIEWER, s.projectId(), "test_review");
    }

    private static String taskIn(Scenario s) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("scoped work")), Scenario.REASON, MILESTONE)).id();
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

    private static TestSyncResult sync(Scenario s, List<CaseInput> cases) {
        return sync(s, false, cases);
    }

    private static TestSyncResult sync(Scenario s, boolean unlinkMissing, List<CaseInput> cases, RenameInput... renames) {
        return s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, null, unlinkMissing, cases, List.of(renames), "commit abc",
                Scenario.REASON));
    }

    private static void pass(Scenario s, String... keys) {
        List<ResultInput> results = Stream.of(keys)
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

    private static TestScopeResult scope(Scenario s, BatchOpInput.TestScope op) {
        return (TestScopeResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(op))
                .results().getFirst();
    }

    private static BatchOpInput.TestScope add(Scenario s, String task, @Nullable String mode, String kind, String pattern) {
        return new BatchOpInput.TestScope(s.projectId(), "task", task, "add", null, null, mode, kind, pattern, null,
                Scenario.REASON);
    }

    private static BatchOpInput.TestScope remove(Scenario s, String task, int selectorNo) {
        return new BatchOpInput.TestScope(s.projectId(), "task", task, "remove", null, null, null, null, null, selectorNo,
                Scenario.REASON);
    }

    private static TestWaiverResult waiver(Scenario s, BatchOpInput.TestWaiver op) {
        return (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(op))
                .results().getFirst();
    }

    private static BatchOpInput.TestWaiver request(Scenario s, String key, String kind) {
        return new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, key, kind, null, null,
                "known failure on the build machine");
    }

    private static TransitionResult review(Scenario s, String actor, String entity, String id, long version, String to) {
        return s.bean(ReviewService.class).review(actor,
                new TransitionCommand(Scenario.uuid(), entity, id, version, to, Scenario.REASON, null, null, null));
    }

    private static TestReadService.View view(Scenario s, String view, @Nullable String id) {
        return s.bean(TestReadService.class).read(new TestReadService.Query(s.projectId(), null, MILESTONE, view, id, null,
                null, null, null));
    }

    @Test
    @DisplayName("TCM-APP-06: a selector picks cases of the head for a task of the milestone; a task of no milestone is refused, and a change that takes an unmet case or empties the scope of open work is refused until the case is met")
    void selectorsAndTheirLimits(Scenario s) {
        enable(s);
        sync(s, List.of(tc("a::one"), tc("a::two"), tc("b::three")));
        String task = taskIn(s);
        String loose = s.newTask("no milestone").id();

        var none = Expect.failure(() -> scope(s, add(s, loose, null, "PREFIX", "a::")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(none).reason()).isEqualTo(ValidationReason.TEST_SCOPE_MILESTONE);

        TestScopeResult first = scope(s, add(s, task, null, "PREFIX", "a::"));
        assertThat(first.selectorNo()).isEqualTo(1);
        assertThat(first.members()).isEqualTo(2);
        assertThat(first.left()).isZero();

        // a::two is not met yet: excluding it would let the task close without it
        var reduced = Expect.failure(() -> scope(s, add(s, task, "EXCLUDE", "KEY", "a::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(reduced).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        pass(s, "a::two");
        TestScopeResult narrowed = scope(s, add(s, task, "EXCLUDE", "KEY", "a::two"));
        assertThat(narrowed.selectorNo()).isEqualTo(2);
        assertThat(narrowed.members()).isEqualTo(1);
        assertThat(narrowed.left()).isEqualTo(1);

        // removing the only include would empty the scope
        var emptied = Expect.failure(() -> scope(s, remove(s, task, 1)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(emptied).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        var stray = Expect.failure(() -> scope(s, new BatchOpInput.TestScope(s.projectId(), "task", task, "remove",
                null, null, null, "KEY", null, 2, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(stray).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);

        TestScopeResult back = scope(s, remove(s, task, 2));
        assertThat(back.members()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE entity = 'TEST_SCOPE' AND entity_id = ?").param(task).query(Long.class).single())
                .isEqualTo(3);

        TestReadService.View read = view(s, "scope", task);
        assertThat(Objects.requireNonNull(read.scope()).selectors()).extracting(TestReadService.SelectorRow::selectorNo)
                .containsExactly(1);
        assertThat(read.gaps()).extracting(TestReadService.GapRow::testRef).containsExactlyInAnyOrder("a::one",
                "a::two");
    }

    @Test
    @DisplayName("TCM-APP-07: Anti-Gaming refuses dropping unmet cases or emptying an open task scope; dropping a met case updates the scope automatically, and removed test_plan review entity is rejected")
    void antiGamingProtectsOpenScopeAndUpdatesOnMetUnlink(Scenario s) {
        enable(s);
        sync(s, keys(20));
        String task = taskIn(s);
        scope(s, add(s, task, null, "PREFIX", "suite::case"));

        List<CaseInput> less = new ArrayList<>(keys(20));
        less.remove(4); // removes unmet suite::case5
        var blocked = Expect.failure(() -> sync(s, true, less), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blocked).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(view(s, "scope", task).gaps()).hasSize(20);

        // Even with test_gate=N, dropping an unmet case from an open scope is refused with TEST_SCOPE_REDUCED
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput("test_gate", List.of("N"), null)), null, TestOwners.OWNER);
        var scopeReduced = Expect.failure(() -> sync(s, true, less), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(scopeReduced).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        gate(s);

        // Passing suite::case5 lets unlinkMissing drop it and shrinks the scope to 19
        pass(s, "suite::case5");
        TestSyncResult shrunk = sync(s, true, less);
        assertThat(shrunk.unlinked()).isEqualTo(1);
        assertThat(view(s, "scope", task).gaps()).hasSize(19);

        // Passing all remaining 19 cases still blocks emptying the open task's scope
        pass(s, less.stream().map(c -> Objects.requireNonNull(c.testRef())).toArray(String[]::new));
        var emptyBlocked = Expect.failure(() -> sync(s, true, List.of(tc("other::case"))),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(emptyBlocked).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // Removed test_plan entity is rejected on ledger_review
        var badEntity = Expect.failure(() -> review(s, Scenario.REVIEWER, "test_plan", UUID.randomUUID().toString(),
                0L, "PUBLISHED"), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(badEntity).reason()).isEqualTo(ValidationReason.UNKNOWN_VALUE);
    }

    @Test
    @DisplayName("TCM-APP-08: an author asks for a waiver of a case in the milestone; one request stands at a time, an unknown case is not found, the author cannot decide it, an approved waiver makes the case waived so the scope may drop it, and a request can be taken back or rejected")
    void waivers(Scenario s) {
        enable(s);
        sync(s, List.of(tc("a::one"), tc("a::two"), tc("a::three")));
        String task = taskIn(s);
        scope(s, add(s, task, null, "PREFIX", "a::"));

        TestWaiverResult asked = waiver(s, request(s, "a::two", "FAIL"));
        assertThat(asked.state()).isEqualTo("REQUESTED");
        assertThat(asked.caseId()).isNotNull();
        var twice = Expect.failure(() -> waiver(s, request(s, "a::two", "SKIP")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(twice).reason()).isEqualTo(ValidationReason.TEST_WAIVER_STANDING);
        Expect.fails(() -> waiver(s, request(s, "z::none", "FAIL")), LookupCode.NOT_FOUND);

        assertThat(view(s, "gaps", null).gaps()).filteredOn(g -> "a::two".equals(g.testRef()))
                .extracting(TestReadService.GapRow::waiverState).containsExactly("REQUESTED");

        s.grant(Scenario.AUTHOR, s.projectId(), "test_review");
        Expect.fails(() -> review(s, Scenario.AUTHOR, "test_waiver", asked.waiverId(), asked.version(), "APPROVED"),
                TransitionCode.SAME_SESSION);
        TransitionResult approved = review(s, Scenario.REVIEWER, "test_waiver", asked.waiverId(), asked.version(),
                "APPROVED");
        assertThat(approved.to()).isEqualTo("APPROVED");
        assertThat(view(s, "scope", task).gaps()).filteredOn(g -> "a::two".equals(g.testRef()))
                .extracting(TestReadService.GapRow::standing).containsExactly("WAIVED");

        // a waived case counts as met, so the scope may let it go
        assertThat(scope(s, add(s, task, "EXCLUDE", "KEY", "a::two")).members()).isEqualTo(2);

        TestWaiverResult other = waiver(s, request(s, "a::three", "NOT_RUN"));
        Expect.fails(() -> waiver(s, new BatchOpInput.TestWaiver(s.projectId(), "withdraw", null, null, null, null, null,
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
    @DisplayName("TCM-APP-09: a waiver survives adding new cases to the milestone, expires when the case is unlinked or disabled, and approving a waiver whose case became inactive is refused with TEST_WAIVER_CASE_INACTIVE")
    void waiverLifecycleAcrossSyncUnlinkAndInactiveCase(Scenario s) {
        enable(s);
        List<CaseInput> three = List.of(tc("a::one"), tc("a::two"), tc("a::three"));
        sync(s, three);
        pass(s, "a::one", "a::three");
        TestWaiverResult asked = waiver(s, request(s, "a::two", "FAIL"));
        review(s, Scenario.REVIEWER, "test_waiver", asked.waiverId(), asked.version(), "APPROVED");
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).waived()).isEqualTo(1);

        // Adding another case to the milestone keeps the approved waiver intact
        List<CaseInput> four = new ArrayList<>(three);
        four.add(tc("a::four"));
        sync(s, four);
        pass(s, "a::four");
        assertThat(view(s, "waivers", null).waivers()).extracting(TestReadService.WaiverRow::state)
                .containsExactly("APPROVED");
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).waived()).isEqualTo(1);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).met()).isEqualTo(3);

        // Unlinking a::two via admin console expires its standing waiver; relinking leaves a::two unmet
        String milestoneId = Objects.requireNonNull(view(s, "catalog", null).milestoneId());
        String caseTwoId = asked.caseId();
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        console.changeCaseMilestone(TestOwners.OWNER, caseTwoId, milestoneId, true, Scenario.uuid());
        assertThat(view(s, "waivers", null).waivers()).isEmpty();
        assertThat(s.ctx().jdbc().sql("SELECT count(*) FROM test_case_waiver WHERE id = ? AND state = 'EXPIRED'").param(asked.waiverId()).query(Long.class).single()).isEqualTo(1);

        console.changeCaseMilestone(TestOwners.OWNER, caseTwoId, milestoneId, false, Scenario.uuid());
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).waived()).isZero();
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::testRef).containsExactly("a::two");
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
        TestWaiverResult again = waiver(s, request(s, "a::two", "FAIL"));
        review(s, Scenario.REVIEWER, "test_waiver", again.waiverId(), again.version(), "APPROVED");
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).waived()).isEqualTo(1);
    }

    @Test
    @DisplayName("TCM-APP-10: Anti-Gaming refuses turning off or unlinking an unmet case on a gated active milestone even outside any open scope; a met case or console override succeeds")
    void turningOffOrDroppingAnUnmetCaseIsRefused(Scenario s) {
        enable(s);
        sync(s, keys(10));
        passAndFail(s, IntStream.rangeClosed(1, 8).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case9", "suite::case10"));
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).met()).isEqualTo(8);

        // Disabling unmet suite::case10 is refused even with no open scope
        turningOffCase10IsRefused(s);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(10);

        // Unlinking unmet suite::case9 is refused too
        List<CaseInput> dropFailing = new ArrayList<>(keys(10));
        dropFailing.remove(8);
        var blockedDrop = Expect.failure(() -> sync(s, true, dropFailing), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blockedDrop).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::testRef)
                .containsExactlyInAnyOrder("suite::case9", "suite::case10");

        // Owner console can unlink unmet suite::case10 cleanly
        String milestoneId = Objects.requireNonNull(view(s, "catalog", null).milestoneId());
        String case10Id = Objects.requireNonNull(view(s, "gaps", null).gaps()).stream()
                .filter(g -> "suite::case10".equals(g.testRef())).findFirst().orElseThrow().caseId();
        s.bean(ConsoleTestService.class).changeCaseMilestone(TestOwners.OWNER, case10Id, milestoneId, true, Scenario.uuid());
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(9);

        // A met case (suite::case8) can be unlinked by the author via unlinkMissing=true
        List<CaseInput> dropPassing = new ArrayList<>(keys(9));
        dropPassing.remove(7);
        TestSyncResult published = sync(s, true, dropPassing);
        assertThat(published.unlinked()).isEqualTo(1);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(8);
    }

    @Test
    @DisplayName("Renaming an active failing case in an open scope to a disabled key or disabling directly is refused (TEST_CASE_UNMET_PROTECTED)")
    void renamingOrDisablingActiveFailingCaseIsBlocked(Scenario s) {
        enable(s);
        sync(s, keys(10));
        String task = taskIn(s);
        scope(s, add(s, task, null, "PREFIX", "suite::case"));
        passAndFail(s, IntStream.rangeClosed(1, 9).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case10"));
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).unmet()).isEqualTo(1);

        // Attempt to silence the failing case in an open scope by renaming it to a new key marked disabled=true
        List<CaseInput> renamedDisabled = new ArrayList<>(keys(9));
        renamedDisabled.add(off("suite::silencedCase"));
        var blockedRename = Expect.failure(() -> sync(s, false, renamedDisabled,
                new RenameInput("suite::case10", "suite::silencedCase")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blockedRename).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).unmet()).isEqualTo(1);

        // Direct disable of failing case is refused with TEST_CASE_UNMET_PROTECTED
        List<CaseInput> directOff = turningOffCase10IsRefused(s);

        // Once suite::case10 passes, disabling it succeeds cleanly (scope retains the 9 remaining cases)
        pass(s, "suite::case10");
        TestSyncResult disabledResult = sync(s, directOff);
        assertThat(disabledResult.disabled()).isEqualTo(1);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(9);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).unmet()).isZero();
    }

    @Test
    @DisplayName("Renames fold the runs of a parameterized test: several unmet old cases renamed to one new case hand their unmet standing to it")
    void severalOldCasesRenamedToOneNewCaseCarryTheirUnmetStandingToIt(Scenario s) {
        enable(s);
        gate(s);
        sync(s, keys(10));
        passAndFail(s, IntStream.rangeClosed(1, 8).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case9", "suite::case10"));

        List<CaseInput> folded = new ArrayList<>(keys(8));
        folded.add(tc("suite::merged"));
        TestSyncResult result = sync(s, false, folded,
                new RenameInput("suite::case9", "suite::merged"),
                new RenameInput("suite::case10", "suite::merged"));

        assertThat(result.renamed()).isEqualTo(2);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(9);
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::testRef)
                .containsExactly("suite::merged");
    }

    @Test
    @DisplayName("A rename onto a case the milestone already holds unmet keeps the gate closed and is accepted; a rename onto a passing case is refused")
    void aRenameOntoAnUnmetCaseOfTheMilestoneIsAcceptedAndOntoAPassingCaseRefused(Scenario s) {
        enable(s);
        gate(s);
        sync(s, keys(3));
        passAndFail(s, List.of("suite::case1"), List.of("suite::case2"));

        // suite::case3 is linked and has not run: the failing suite::case2 renamed onto it leaves one unmet case
        TestSyncResult onto = sync(s, false, List.of(tc("suite::case1"), tc("suite::case3")),
                new RenameInput("suite::case2", "suite::case3"));
        assertThat(onto.renamed()).isEqualTo(1);
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::testRef)
                .containsExactly("suite::case3");

        // the unmet suite::case3 renamed onto the passing suite::case1 would close the gate: refused
        var laundered = Expect.failure(() -> sync(s, false, List.of(tc("suite::case1")),
                new RenameInput("suite::case3", "suite::case1")), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(laundered).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(view(s, "gaps", null).gaps()).extracting(TestReadService.GapRow::testRef)
                .containsExactly("suite::case3");
    }

    private static void gate(Scenario s) {
        switchOn(s, "test_gate");
    }

    private static void switchOn(Scenario s, String attribute) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput(attribute, List.of("Y"), null)), null, TestOwners.OWNER);
    }

    /** Syncs suite::case1..9 with the unmet suite::case10 turned off, expects the refusal, and returns that manifest. */
    private static List<CaseInput> turningOffCase10IsRefused(Scenario s) {
        List<CaseInput> case10Off = new ArrayList<>(keys(9));
        case10Off.add(off("suite::case10"));
        var refused = Expect.failure(() -> sync(s, case10Off), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refused).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        return case10Off;
    }

    @Test
    @DisplayName("After reviewer return, pre-return PASS results do not satisfy Anti-Gaming on EXCLUDE, tag mutation, or unlink")
    void afterReturnPreReturnPassDoesNotSatisfyAntiGaming(Scenario s) {
        enable(s);
        gate(s);
        sync(s, List.of(
                new CaseInput("UNIT", "a::one", "a::one", "Verify one", null, null, null, null, "junit", null,
                        List.of("core"), null),
                new CaseInput("UNIT", "a::two", "a::two", "Verify two", null, null, null, null, "junit", null,
                        List.of("core"), null)));
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "core"));
        pass(s, "a::one", "a::two");

        TransitionService transitions = s.bean(TransitionService.class);
        TransitionResult completed = transitions.transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, s.task(task).version(), "COMPLETED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        null));
        // Reviewer returns the task to ACTIVE at a later instant: pre-return PASS results no longer satisfy the scope
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TransitionResult returned = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                new TransitionCommand(Scenario.uuid(), "task", task, completed.version(), "ACTIVE", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER), null, null));
        assertThat(returned.to()).isEqualTo("ACTIVE");

        // 1) test_scope EXCLUDE of a::two must be refused (TEST_SCOPE_REDUCED)
        var excludeBlocked = Expect.failure(() -> scope(s, add(s, task, "EXCLUDE", "KEY", "a::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(excludeBlocked).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // 2) ledger_test_case_save mutating tags of a::two out of scope must be refused (TEST_SCOPE_REDUCED)
        TestReadService.View cat = view(s, "catalog", null);
        String caseTwoId = Objects.requireNonNull(cat.cases()).stream()
                .filter(c -> "a::two".equals(c.testRef())).findFirst().orElseThrow().id();
        String milestoneId = Objects.requireNonNull(cat.milestoneId());
        var tagBlocked = Expect.failure(() -> s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR,
                new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), caseTwoId, 0L, null, null, null, null, null,
                        null, null, null, null, null, List.of("other"), null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(tagBlocked).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // 3) test_case_milestone unlink of a::two under test_gate=Y must be refused (TEST_CASE_UNMET_PROTECTED)
        var unlinkBlocked = Expect.failure(() -> s.bean(LinkService.class).link(Scenario.AUTHOR,
                new LinkCommand(Scenario.uuid(), "test_case_milestone", caseTwoId, milestoneId, Scenario.REASON,
                        true)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(unlinkBlocked).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        // 4) a sync that turns a::two off, or leaves it out with unlink_missing, must be refused as the unlink is
        CaseInput one = new CaseInput("UNIT", "a::one", "a::one", "Verify one", null, null, null, null, "junit", null,
                null, null);
        var turnedOff = Expect.failure(() -> sync(s, List.of(one, off("a::two"))), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(turnedOff).path()).isEqualTo("cases");
        assertThat(Expect.firstIssue(turnedOff).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(Expect.firstIssue(turnedOff).reasonArgs()).containsExactly(caseTwoId, MILESTONE);
        var leftOut = Expect.failure(() -> sync(s, true, List.of(one)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(leftOut).path()).isEqualTo("unlink_missing");
        assertThat(Expect.firstIssue(leftOut).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);
        assertThat(Expect.firstIssue(leftOut).reasonArgs()).containsExactly(caseTwoId, MILESTONE);

        // Once a::two passes AFTER the return, excluding it is allowed again
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        pass(s, "a::two");
        TestScopeResult allowed = scope(s, add(s, task, "EXCLUDE", "KEY", "a::two"));
        assertThat(allowed.members()).isEqualTo(1);
    }

    @Test
    @DisplayName("COMPLETED task test scope remains protected against narrowing before reviewer decision")
    void completedOwnerScopeRemainsProtectedAgainstNarrowing(Scenario s) {
        enable(s);
        gate(s);
        sync(s, List.of(tc("c::one"), tc("c::two")));
        String task = taskIn(s);
        scope(s, add(s, task, null, "PREFIX", "c::"));
        passAndFail(s, List.of("c::one"), List.of("c::two"));

        // Complete the task with a test waiver while c::two is FAIL
        TransitionResult completed = s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, s.task(task).version(), "COMPLETED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        "Temporary waiver pending fixture repair"));
        assertThat(completed.to()).isEqualTo("COMPLETED");

        // While COMPLETED (unverified), excluding failing c::two must STILL be refused
        var blocked = Expect.failure(() -> scope(s, add(s, task, "EXCLUDE", "KEY", "c::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(blocked).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);

        // After reviewer verifies the task, terminal VERIFIED state is no longer protected
        TransitionResult verified = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                new TransitionCommand(Scenario.uuid(), "task", task, completed.version(), "VERIFIED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER), null, null));
        assertThat(verified.to()).isEqualTo("VERIFIED");
        TestScopeResult afterVerify = scope(s, add(s, task, "EXCLUDE", "KEY", "c::two"));
        assertThat(afterVerify.members()).isEqualTo(1);
    }

    @Test
    @DisplayName("A returned task moved to CANCELLED keeps its scope protected, so cancelling, narrowing and reopening cannot drop a case that was not run again after the return")
    void aCancelledTaskCannotNarrowItsScopeOnTheWayBackToWork(Scenario s) {
        enable(s);
        gate(s);
        sync(s, List.of(tc("r::one"), tc("r::two")));
        String task = taskIn(s);
        scope(s, add(s, task, null, "PREFIX", "r::"));
        pass(s, "r::one", "r::two");

        TransitionService transitions = s.bean(TransitionService.class);
        TransitionResult completed = transitions.transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, s.task(task).version(), "COMPLETED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        null));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TransitionResult returned = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                new TransitionCommand(Scenario.uuid(), "task", task, completed.version(), "ACTIVE", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER), null, null));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TransitionResult cancelled = transitions.transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, returned.version(), "CANCELLED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null, null));
        assertThat(cancelled.to()).isEqualTo("CANCELLED");

        var excluded = Expect.failure(() -> scope(s, add(s, task, "EXCLUDE", "KEY", "r::two")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(excluded).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        assertThat(view(s, "scope", task).gaps()).extracting(TestReadService.GapRow::testRef)
                .containsExactlyInAnyOrder("r::one", "r::two");
    }

    @Test
    @DisplayName("An issue set to NOT_AN_ISSUE or MERGED keeps its scope protected, because the author can reopen it")
    void anIssueClosedByItsAuthorKeepsItsScopeProtected(Scenario s) {
        enable(s);
        gate(s);
        sync(s, List.of(tc("n::one"), tc("n::two")));
        String issue = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "issue", null,
                0L, Fields.of(s.issueFields("scoped issue")), Scenario.REASON, MILESTONE)).id();
        scope(s, new BatchOpInput.TestScope(s.projectId(), "issue", issue, "add", null, null, null, "PREFIX", "n::",
                null, Scenario.REASON));
        pass(s, "n::one");

        TransitionResult closed = s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "issue", issue, s.issue(issue).version(), "NOT_AN_ISSUE",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        null));
        assertThat(closed.to()).isEqualTo("NOT_AN_ISSUE");

        var excluded = Expect.failure(() -> scope(s, new BatchOpInput.TestScope(s.projectId(), "issue", issue, "add",
                null, null, "EXCLUDE", "KEY", "n::two", null, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(excluded).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
    }
}
