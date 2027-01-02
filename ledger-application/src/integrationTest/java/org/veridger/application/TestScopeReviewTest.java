// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.history.Change;
import org.veridger.application.read.TestReadService;
import org.veridger.application.read.VerifiedDetailService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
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
import org.veridger.application.write.WriteResult.TestLinkResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.ErrorCode;
import org.veridger.domain.error.LookupCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.testing.TestOwners;

/**
 * The test scope of an issue or a task (its selectors and the cases they pick from the milestone), and what
 * happens to a case that leaves it before it is met.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class TestScopeReviewTest {

    private static final String MILESTONE = "15.1.0";

    private static void enable(Scenario s) {
        TestRuns.enable(s, MILESTONE);
    }

    private static String taskIn(Scenario s) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "task", null, 0L,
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
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, TestResultsCommand.of(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, "linux", results, Scenario.REASON));
    }

    private static TestLinkResult scope(Scenario s, BatchOpInput.TestLink op) {
        return (TestLinkResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(op))
                .results().getFirst();
    }

    private static BatchOpInput.TestLink add(Scenario s, String task, @Nullable String mode, String kind, String pattern) {
        return TestRuns.rule(s, "task", task, mode, kind, pattern);
    }

    /** The operation that takes the case with this title out of the scope of the task. */
    private static BatchOpInput.TestLink exclude(Scenario s, String task, String title) {
        return add(s, task, "EXCLUDE", "CASE", TestRuns.caseId(s, title));
    }

    private static BatchOpInput.TestLink remove(Scenario s, String task, int selectorNo) {
        return new BatchOpInput.TestLink(s.projectId(), "task", task, "remove", null, null, null, null, null, null, selectorNo,
                Scenario.REASON);
    }

    private static TestReadService.View view(Scenario s, String view, @Nullable String id) {
        return s.bean(TestReadService.class).read(TestRuns.query(s.projectId(), null, MILESTONE, view, id), Set.of());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8746")
    @Test
    @DisplayName("TCM-APP-06: a selector picks cases of the head for a task of the milestone; a task of no milestone is refused; a rule takes an unmet case out of the scope of open work, and the last rule leaves the scope empty; work that moved to another milestone gives up the rules of the old one and gets those of the new one")
    void selectorsAndTheirLimits(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two", "b::three");
        String task = taskIn(s);
        String loose = s.newTask("no milestone").id();

        var none = Expect.failure(() -> scope(s, add(s, loose, null, "TAG", "a")),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(none).reason()).isEqualTo(ValidationReason.TEST_SCOPE_MILESTONE);

        TestLinkResult first = scope(s, add(s, task, null, "TAG", "a"));
        assertThat(first.linkNo()).isEqualTo(1);
        assertThat(first.members()).isEqualTo(2);
        assertThat(first.left()).isZero();

        TestLinkResult narrowed = scope(s, exclude(s, task, "a::two"));
        assertThat(narrowed.linkNo()).isEqualTo(2);
        assertThat(narrowed.members()).isEqualTo(1);
        assertThat(narrowed.left()).isEqualTo(1);

        var stray = Expect.failure(() -> scope(s, new BatchOpInput.TestLink(s.projectId(), "task", task, "remove",
                null, null, null, "CASE", null, null, 2, Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(stray).reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);

        TestLinkResult back = scope(s, remove(s, task, 2));
        assertThat(back.members()).isEqualTo(2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM history WHERE entity = 'TEST_SCOPE' AND entity_id = ?").param(task).query(Long.class).single())
                .isEqualTo(3);

        TestReadService.View read = view(s, "links", task);
        assertThat(Objects.requireNonNull(read.links()).links()).extracting(TestReadService.LinkRow::linkNo)
                .containsExactly(1);
        assertThat(read.gaps()).extracting(TestReadService.GapRow::title).containsExactlyInAnyOrder("a::one",
                "a::two");

        s.ensureMilestone("15.2.0");
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                BatchOpInput.Milestone.of(s.projectId(), "15.2.0", Scenario.REASON, null, null, taskItem(task), null),
                BatchOpInput.Milestone.of(s.projectId(), MILESTONE, Scenario.REASON, null, null, null, taskItem(task))));
        assertThatThrownBy(() -> scope(s, new BatchOpInput.TestLink(s.projectId(), "task", task, "remove", null, "15.2.0", null, null,
                null, null, 1, Scenario.REASON)))
                .satisfies(refusal("ops[0].milestone_id", ValidationReason.TEST_SCOPE_MILESTONE, "15.2.0"));

        TestLinkResult emptied = scope(s, remove(s, task, 1));
        assertThat(emptied.members()).isZero();
        assertThat(emptied.left()).isEqualTo(2);
        TestRuns.newCase(s, "c::four", "15.2.0");
        assertThat(scope(s, add(s, task, null, "TAG", "c")).members()).isEqualTo(1);
    }

    private static BatchOpInput.MilestoneItems taskItem(String task) {
        return new BatchOpInput.MilestoneItems(null, null, List.of(task));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7402")
    @Test
    @DisplayName("TCM-APP-07: a suite that lost the test of a case keeps the case in the milestone and in the scope of open work; the author takes it off the milestone and the scope shrinks with it; a task whose scope became empty is not complete without a reason")
    void aCaseWithoutATestIsTakenOutAndTheScopeFollows(Scenario s) {
        enable(s);
        sync(s, titles(3));
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "suite"));
        String milestoneId = Objects.requireNonNull(view(s, "catalog", null).milestoneId());

        // the suite no longer has the test of suite::case3: the case stays where it was, without a test
        sync(s, titles(2));
        assertThat(view(s, "links", task).gaps()).hasSize(3)
                .filteredOn(TestReadService.GapRow::withoutTest).extracting(TestReadService.GapRow::title)
                .containsExactly("suite::case3");
        TestRuns.unlink(s, "suite::case3", milestoneId);
        assertThat(view(s, "links", task).gaps()).hasSize(2);

        // the gate still asks for a scope: a task cannot be completed by taking all its cases away
        TestRuns.unlink(s, "suite::case2", milestoneId);
        TestRuns.unlink(s, "suite::case1", milestoneId);
        assertThat(view(s, "links", task).gaps()).isEmpty();
        assertThat(Expect.failure(() -> s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, s.task(task).version(), "COMPLETED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null, null, null, null, null)),
                TransitionCode.TESTS_INCOMPLETE).args()).anyMatch(arg -> arg.contains("members=0"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7404")
    @Test
    @DisplayName("TCM-APP-10: outside any scope too the author turns off the test of an unmet case, and the author and the owner take a failed case off the milestone")
    void anUnmetCaseIsTurnedOffAndTakenOff(Scenario s) {
        enable(s);
        sync(s, titles(10));
        passAndFail(s, IntStream.rangeClosed(1, 8).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case9", "suite::case10"));
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).met()).isEqualTo(8);

        // the author turns the test of the failed suite::case10 off, and the owner takes the case off the milestone
        assertThat(TestRuns.sync(s, MILESTONE, withCase10Off(s)).milestoneDisabled()).isEqualTo(1);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(9);

        String milestoneId = Objects.requireNonNull(view(s, "catalog", null).milestoneId());
        s.bean(ConsoleTestService.class).changeCaseMilestone(TestOwners.OWNER, TestRuns.caseId(s, "suite::case10"),
                milestoneId, true, Scenario.uuid());
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(9);

        // The author takes the failed suite::case9 off, and nothing unmet is left
        TestRuns.unlink(s, "suite::case9", milestoneId);
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(8);
        assertThat(view(s, "gaps", null).gaps()).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10009")
    @Test
    @DisplayName("Turning off the test of a failing case takes it out of the scope of open work, also under another name of the test, and the work shows it as dropped until the test is on again")
    void aFailingCaseThatIsTurnedOffStaysInSight(Scenario s) {
        enable(s);
        sync(s, titles(10));
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "suite"));
        passAndFail(s, IntStream.rangeClosed(1, 9).mapToObj(i -> "suite::case" + i).toList(),
                List.of("suite::case10"));
        assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).unmet()).isEqualTo(1);

        // another name of the turned off test hides nothing: the case is told by its number
        List<TestInput> renamedDisabled = new ArrayList<>(TestRuns.tests(s, titles(9)));
        renamedDisabled.add(new TestInput("suite::silencedCase", "UNIT", List.of(TestRuns.caseId(s, "suite::case10")),
                null, null, true));
        for (List<TestInput> off : List.of(renamedDisabled, withCase10Off(s))) {
            assertThat(TestRuns.sync(s, MILESTONE, off).milestoneDisabled()).isEqualTo(1);
            assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).members()).isEqualTo(9);
            assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(TestRuns.caseId(s, "suite::case10"));

            sync(s, titles(10));
            assertThat(Objects.requireNonNull(view(s, "catalog", null).tally()).unmet()).isEqualTo(1);
            assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
        }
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
        assertThat(((TestLinkResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), rules).results()
                .getLast()).members()).isEqualTo(60);
        assertThat(Objects.requireNonNull(view(s, "links", task).links()).links()).hasSize(60);

        String unknown = s.code() + "-TC-UNIT-9999";
        assertThat(Expect.failure(() -> scope(s, add(s, task, null, "CASE", unknown)), LookupCode.NOT_FOUND).args())
                .containsExactly("test_case", unknown);
        assertThat(Objects.requireNonNull(view(s, "links", task).links()).links()).hasSize(60);
    }

    /** The tests of suite::case1..9, and the one of suite::case10 turned off. */
    private static List<TestInput> withCase10Off(Scenario s) {
        List<TestInput> case10Off = new ArrayList<>(TestRuns.tests(s, titles(9)));
        case10Off.add(TestRuns.test(s, "suite::case10", true));
        return case10Off;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7406")
    @Test
    @DisplayName("After a reviewer returned the work a pass from before the return does not meet a case: an EXCLUDE rule, new tags or a turned off test that takes it out is shown as a drop, and one after a new pass is not")
    void aCaseIsOwedAgainAfterAReturn(Scenario s) {
        enable(s);
        gate(s);
        sync(s, "a::one", "a::two");
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "a"));
        pass(s, "a::one", "a::two");

        // Reviewer returns the task to ACTIVE at a later instant: pre-return PASS results no longer satisfy the scope
        completedThenReturned(s, task);

        String two = TestRuns.caseId(s, "a::two");
        int excluded = Objects.requireNonNull(scope(s, exclude(s, task, "a::two")).linkNo());
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(two);
        scope(s, remove(s, task, excluded));
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();

        retag(s, two, 0L, "other");
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(two);
        retag(s, two, 1L, "a");
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();

        TestRuns.sync(s, MILESTONE, List.of(TestRuns.test(s, "a::one", false), TestRuns.test(s, "a::two", true)));
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(two);
        sync(s, "a::one", "a::two");
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();

        // a pass after the return meets the case, so nobody has to look at it when it goes
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        pass(s, "a::two");
        TestLinkResult allowed = scope(s, exclude(s, task, "a::two"));
        assertThat(allowed.members()).isEqualTo(1);
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
    }

    private static void retag(Scenario s, String caseId, long version, String tag) {
        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), caseId,
                version, null, null, null, null, null, null, null, null, null, null, null, List.of(TestRuns.tag(s, tag)), null, null,
                null, Scenario.REASON));
    }

    /** Completes the task with its author; a minute later the reviewer returns it to work. */
    private static TransitionResult completedThenReturned(Scenario s, String task) {
        TransitionResult completed = s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "task", task, s.task(task).version(), "COMPLETED",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        null, null, null, null));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        TransitionResult returned = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                new TransitionCommand(Scenario.uuid(), "task", task, completed.version(), "ACTIVE", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER), null, null, null, null, null));
        assertThat(returned.to()).isEqualTo("ACTIVE");
        return returned;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7407")
    @Test
    @DisplayName("an unmet case that leaves the scope of a completed task is shown to its reviewer; once the task is verified a case that leaves is not")
    void aCaseThatLeavesCompletedWorkIsShownUntilItIsVerified(Scenario s) {
        enable(s);
        gate(s);
        sync(s, "c::one", "c::two");
        String task = taskIn(s);
        scope(s, add(s, task, null, "TAG", "c"));
        passAndFail(s, List.of("c::one"), List.of("c::two"));

        // the owner completes the task while c::two fails
        s.bean(ItemStatusService.class).change(TestOwners.OWNER, Scenario.uuid(), "task", task, s.task(task).version(),
                "COMPLETED", Scenario.REASON, null, "Temporary waiver pending fixture repair");

        int excluded = Objects.requireNonNull(scope(s, exclude(s, task, "c::two")).linkNo());
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(TestRuns.caseId(s, "c::two"));
        scope(s, remove(s, task, excluded));

        TransitionResult verified = s.bean(ReviewService.class).review(Scenario.REVIEWER,
                new TransitionCommand(Scenario.uuid(), "task", task, s.task(task).version(), "VERIFIED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.REVIEWER), null, null, null, null, null));
        assertThat(verified.to()).isEqualTo("VERIFIED");
        TestLinkResult afterVerify = scope(s, exclude(s, task, "c::two"));
        assertThat(afterVerify.members()).isEqualTo(1);
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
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
        List<TestScopeRepository.Link> selectors = scopes.links(s.projectId(), owner);

        assertThatThrownBy(() -> move(s, task, other, batched))
                .satisfies(refusal(batched ? "ops[0].project_id" : "project_id", ValidationReason.TEST_SCOPE_REDUCED, "1", "2", "0"));

        assertThat(s.task(task).projectId().value()).isEqualTo(s.projectId());
        assertThat(scopes.links(s.projectId(), owner)).isEqualTo(selectors);
        assertThat(scopes.members(owner)).hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10434")
    @ParameterizedTest(name = "in a batch: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("an open task whose cases are all met does not move to another project either: the scope would be emptied")
    void aTaskWhoseCasesAreAllMetDoesNotMove(boolean batched, Scenario s) {
        enable(s);
        sync(s, "m::one", "m::two");
        String task = movableTask(s);
        scope(s, add(s, task, null, "TAG", "m"));
        pass(s, "m::one", "m::two");
        String other = projectForTests(s);

        assertThatThrownBy(() -> move(s, task, other, batched))
                .satisfies(refusal(batched ? "ops[0].project_id" : "project_id", ValidationReason.TEST_SCOPE_REDUCED, "0", "2", "0"));

        assertThat(s.task(task).projectId().value()).isEqualTo(s.projectId());
        assertThat(s.bean(TestScopeRepository.class).members(new TestScopeRepository.Owner("TASK", task))).hasSize(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10435")
    @ParameterizedTest(name = "in a batch: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("a task with a selector that picks no case, in a milestone that is closed, moves to another project without it")
    void aTaskWithAnEmptyScopeInAClosedMilestoneMoves(boolean batched, Scenario s) {
        enable(s);
        String task = movableTask(s);
        scope(s, add(s, task, null, "TAG", "m"));
        MilestoneService milestones = s.bean(MilestoneService.class);
        String closed = milestones.list(s.projectId(), true).stream().filter(m -> MILESTONE.equals(m.name())).findFirst()
                .orElseThrow().id();
        s.storeMilestoneStatus(closed, MilestoneStatus.CLOSED);
        String other = projectForTests(s);

        move(s, task, other, batched);

        assertThat(s.task(task).projectId().value()).isEqualTo(other);
        assertThat(s.bean(TestScopeRepository.class).links(s.projectId(), new TestScopeRepository.Owner("TASK", task))).isEmpty();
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
        assertThat(scopes.links(s.projectId(), owner)).isEmpty();
        List<HistoryEntry> ended = s.history(HistoryEntity.TEST_SCOPE, task).stream().skip(2).toList();
        assertThat(ended).extracting(HistoryEntry::projectId).containsExactly(s.projectId(), s.projectId());
        assertThat(ended).extracting(row -> s.changes(Objects.requireNonNull(row.id())).entries().get("link"))
                .containsExactly(new Change("#1 INCLUDE TAG M", null), new Change("#2 INCLUDE TAG N", null));

        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.add(other, "next", null);
        String next = milestones.list(other, true).getFirst().id();
        milestones.changeItemLink(other, next, HistoryEntity.TASK, task, true);
        TestLinkResult scoped = scope(s, new BatchOpInput.TestLink(other, "task", task, "add", null, null, null, "KIND",
                "UNIT", null, null, Scenario.REASON));
        assertThat(scoped.milestoneId()).isEqualTo(next);
        assertThat(scoped.linkNo()).isEqualTo(1);
    }

    /** A task in the milestone whose id names no project, so that it can move. */
    private static String movableTask(Scenario s) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "task",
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
            s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(BatchOpInput.Save.of("task",
                    Fields.of("project_id", target), Scenario.REASON, task, version)));
        } else {
            s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit("task", task, version, Map.of("project_id", target)));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10014")
    @Test
    @DisplayName("a case that leaves a returned task while it is cancelled is shown as dropped, as the task can go back to work")
    void aCaseThatLeavesACancelledTaskIsShown(Scenario s) {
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
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null, null, null, null, null));
        assertThat(cancelled.to()).isEqualTo("CANCELLED");

        scope(s, exclude(s, task, "r::two"));
        assertThat(TestRuns.dropped(s, "TASK", task)).containsExactly(TestRuns.caseId(s, "r::two"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10015")
    @Test
    @DisplayName("a case that leaves an issue which its author closed as no issue is still shown as dropped")
    void aCaseThatLeavesAnIssueClosedByItsAuthorIsShown(Scenario s) {
        enable(s);
        gate(s);
        sync(s, "n::one", "n::two");
        String issue = s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), "issue", null,
                0L, Fields.of(s.issueFields("scoped issue")), Scenario.REASON, MILESTONE)).id();
        scope(s, TestRuns.rule(s, "issue", issue, null, "TAG", "n"));
        pass(s, "n::one");

        TransitionResult closed = s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                new TransitionCommand(Scenario.uuid(), "issue", issue, s.issue(issue).version(), "NOT_AN_ISSUE",
                        Scenario.REASON, Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), null,
                        null, null, null, null));
        assertThat(closed.to()).isEqualTo("NOT_AN_ISSUE");

        String two = TestRuns.caseId(s, "n::two");
        scope(s, TestRuns.rule(s, "issue", issue, "EXCLUDE", "CASE", two));
        assertThat(TestRuns.dropped(s, "ISSUE", issue)).containsExactly(two);
    }

    /** A specification or a task of the milestone with two items, each of which a case of its own is linked to. */
    private static String itemized(Scenario s, String entity, String field, Map<String, String> fields, String pays,
            String ships) {
        fields.put(field, "1. Pays\n2. Ships\n");
        String id = s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), entity, null, 0L,
                Fields.of(fields), Scenario.REASON, MILESTONE)).id();
        List<String> cases = List.of(pays, ships);
        for (int item = 1; item <= cases.size(); item++) {
            scope(s, new BatchOpInput.TestLink(s.projectId(), entity, id, "add", null, null, null, "CASE", cases.get(item - 1),
                    item, null, Scenario.REASON));
        }
        return id;
    }

    private static void complete(Scenario s, String entity, String id, long version) {
        s.bean(TransitionService.class).transition(Scenario.AUTHOR, s.withEvidence(Scenario.AUTHOR,
                s.move(entity, id, version, "COMPLETED", Scenario.EVIDENCE)));
    }

    private static void write(Scenario s, String entity, String id, long version, String field, String text) {
        s.bean(SaveService.class).save(Scenario.AUTHOR, s.edit(entity, id, version, Map.of(field, text)));
    }

    /** Takes the second item out of the completed text, returns the work asking it back, and writes it again. */
    private static void askBack(Scenario s, String entity, String id, String field, LongSupplier version) {
        write(s, entity, id, version.getAsLong(), field, "1. Pays\n");
        complete(s, entity, id, version.getAsLong());
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(entity.toUpperCase(Locale.ROOT), id);
        String ships = s.bean(TestItemRepository.class).dropsOf(owner).getFirst().key();
        s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), entity, id,
                version.getAsLong(), "ACTIVE", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.REVIEWER), null, null, null, null, List.of(ships)));
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
        write(s, entity, id, version.getAsLong(), field, "1. Pays\n2. Ships\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10789")
    @Test
    @DisplayName("an item asked back whose linked case was retired is shown as not met, as the completion of the specification "
            + "decides it")
    void anItemOfARetiredCaseIsNotShownAsMet(Scenario s) {
        enable(s);
        String pays = TestRuns.newCase(s, "i::pays", MILESTONE).id();
        String ships = TestRuns.newCase(s, "i::ships", MILESTONE).id();
        String spec = itemized(s, "spec", "acceptance_criteria", s.specFields("pays and ships"), pays, ships);
        LongSupplier version = () -> s.spec(spec).version();
        askBack(s, "spec", spec, "acceptance_criteria", version);
        VerifiedDetailService details = s.bean(VerifiedDetailService.class);
        assertThat(details.spec(spec).askedItems()).singleElement()
                .satisfies(item -> assertThat(item.met()).isTrue());

        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), ships,
                0L, null, null, null, null, null, null, null, null, null, null, null, null, "RETIRED", null, null,
                Scenario.REASON));

        assertThat(details.spec(spec).askedItems()).singleElement()
                .satisfies(item -> assertThat(item.met()).isFalse());
        Expect.fails(() -> complete(s, "spec", spec, version.getAsLong()), TransitionCode.ITEMS_NOT_RETURNED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10790")
    @Test
    @DisplayName("an item asked back from a task that left the milestone of its links is shown as not met, as the completion "
            + "decides it")
    void anItemOfAMilestoneThatTheTaskLeftIsNotShownAsMet(Scenario s) {
        enable(s);
        // the test gate is off, so that only the item asked back holds the completion
        TestRuns.attribute(s, "test_gate", "N");
        String pays = TestRuns.newCase(s, "j::pays", MILESTONE).id();
        String ships = TestRuns.newCase(s, "j::ships", MILESTONE).id();
        String task = itemized(s, "task", "success_condition", s.taskFields("pays and ships"), pays, ships);
        LongSupplier version = () -> s.task(task).version();
        askBack(s, "task", task, "success_condition", version);
        pass(s, "j::pays", "j::ships");
        VerifiedDetailService details = s.bean(VerifiedDetailService.class);
        assertThat(details.task(task).askedItems()).singleElement()
                .satisfies(item -> assertThat(item.met()).isTrue());

        s.bean(MilestoneService.class).changeItemLink(s.projectId(),
                s.bean(MilestoneRepository.class).find(s.projectId(), MILESTONE).orElseThrow().id(), HistoryEntity.TASK, task,
                false);

        assertThat(details.task(task).askedItems()).singleElement()
                .satisfies(item -> assertThat(item.met()).isFalse());
        Expect.fails(() -> complete(s, "task", task, version.getAsLong()), TransitionCode.ITEMS_NOT_RETURNED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB01")
    @Test
    @DisplayName("with both gates off, the completion of a task that owes items waits for a publication in the milestone of its "
            + "links and is refused when that publication fails a case of an item")
    void aCompletionThatOwesItemsWaitsForAPublication(Scenario s) throws Exception {
        enable(s);
        TestRuns.attribute(s, "test_gate", "N");
        String pays = TestRuns.newCase(s, "k::pays", MILESTONE).id();
        String ships = TestRuns.newCase(s, "k::ships", MILESTONE).id();
        String task = itemized(s, "task", "success_condition", s.taskFields("pays and ships"), pays, ships);
        LongSupplier version = () -> s.task(task).version();
        askBack(s, "task", task, "success_condition", version);
        pass(s, "k::pays", "k::ships");
        String publisher = s.actorWith("test_upload");
        TransitionCommand completion = s.withEvidence(Scenario.AUTHOR,
                s.move("task", task, version.getAsLong(), "COMPLETED", Scenario.EVIDENCE));

        HeldTransaction<?> publication = HeldTransaction.start(s.ctx(), () -> s.bean(TestSyncService.class).results(publisher,
                TestResultsCommand.of(Scenario.uuid(), s.projectId(), null, MILESTONE, null, "linux",
                        List.of(TestRuns.result(s, "k::ships", "FAIL")), Scenario.REASON)));
        Optional<ErrorCode> outcome = publication.commitAgainst(
                () -> s.bean(TransitionService.class).transition(Scenario.AUTHOR, completion));

        assertThat(outcome).contains(TransitionCode.ITEMS_NOT_RETURNED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWB02")
    @Test
    @DisplayName("the completion of a specification that owes items waits for the retirement of a linked case that no milestone "
            + "holds and is refused")
    void aCompletionThatOwesItemsWaitsForARetirementOfItsCase(Scenario s) throws Exception {
        enable(s);
        String pays = TestRuns.newCase(s, "l::pays", MILESTONE).id();
        String ships = TestRuns.newCase(s, "l::ships", MILESTONE).id();
        String spec = itemized(s, "spec", "acceptance_criteria", s.specFields("pays and ships"), pays, ships);
        LongSupplier version = () -> s.spec(spec).version();
        askBack(s, "spec", spec, "acceptance_criteria", version);
        TestRuns.unlink(s, "l::ships",
                s.bean(MilestoneRepository.class).find(s.projectId(), MILESTONE).orElseThrow().id());
        String retirer = s.actorWith("test_sync");
        TransitionCommand completion = s.withEvidence(Scenario.AUTHOR,
                s.move("spec", spec, version.getAsLong(), "COMPLETED", Scenario.EVIDENCE));

        HeldTransaction<?> retirement = HeldTransaction.start(s.ctx(), () -> s.bean(TestSyncService.class).saveCase(retirer,
                new TestCaseSaveCommand(Scenario.uuid(), s.projectId(), ships, 0L, null, null, null, null, null, null, null,
                        null, null, null, null, null, "RETIRED", null, null, Scenario.REASON)));
        Optional<ErrorCode> outcome = retirement.commitAgainst(
                () -> s.bean(TransitionService.class).transition(Scenario.AUTHOR, completion));

        assertThat(outcome).contains(TransitionCode.ITEMS_NOT_RETURNED);
    }
}
