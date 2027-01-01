// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.DetailScreens;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.TestsCards;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.read.TestReadService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestRuns;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestSyncCommand.TestInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.value.IdOrder;
import org.veridger.testing.TestOwners;
import org.veridger.testing.database.LockWaits;

/**
 * The test gate of a completion: a task or issue completes only when it has a test scope and every case of the scope is met
 * (after the last return by a reviewer). Work without a case is completed for a reason; work with unmet cases only by the owner,
 * for a reason too. The reason is kept with the counts it was decided on;
 * and a milestone whose published plan has an unmet case is not ready to close.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class TestGateTest {

    private static final String MILESTONE = "15.1.0";
    private static final String WAIVER = "The two cases need the hardware rig, which is offline this week.";

    private static void enable(Scenario s) {
        TestRuns.enable(s, MILESTONE);
    }

    private static String taskIn(Scenario s) {
        return workIn(s, HistoryEntity.TASK, s.taskFields("gated work"));
    }

    private static String workIn(Scenario s, HistoryEntity kind, Map<String, String> fields) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, SaveCommand.of(Scenario.uuid(), kind.token(), null, 0L,
                Fields.of(fields), Scenario.REASON, MILESTONE)).id();
    }

    private static void sync(Scenario s, String... titles) {
        TestRuns.sync(s, MILESTONE, titles);
    }

    private static void publish(Scenario s, String outcome, String... titles) {
        TestRuns.publish(s, MILESTONE, outcome, titles);
    }

    private static void scope(Scenario s, String task, String tag) {
        scope(s, HistoryEntity.TASK, task, tag);
    }

    private static void scope(Scenario s, HistoryEntity kind, String id, String tag) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(TestRuns.rule(s, kind.token(), id, null, "TAG", tag)));
    }

    /** Gives the task a scope of the one case with this title. */
    private static void scopeOfCase(Scenario s, String task, String title) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(TestRuns.rule(s, "task", task, null, "CASE", TestRuns.caseId(s, title))));
    }

    private static TransitionResult complete(Scenario s, String task, @Nullable String testsWaiver) {
        return s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task",
                task, s.task(task).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), null, testsWaiver, null, null, null));
    }

    /** Completes the issue or task as the owner at the admin console, with the reasons given there. */
    private static void completeAsOwner(Scenario s, HistoryEntity kind, String id, @Nullable String verificationWaiver,
            @Nullable String testsWaiver) {
        s.bean(ItemStatusService.class).change(TestOwners.OWNER, Scenario.uuid(), kind.token(), id,
                VerificationRuleTest.version(s, kind, id), VerificationRuleTest.done(kind), Scenario.REASON, verificationWaiver,
                testsWaiver);
    }

    private static List<TestCompletionWaiverRepository.Waiver> waivers(Scenario s, String task) {
        return waivers(s, HistoryEntity.TASK, task);
    }

    private static List<TestCompletionWaiverRepository.Waiver> waivers(Scenario s, HistoryEntity kind, String id) {
        return s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.of(kind), id);
    }

    private static TransitionResult complete(Scenario s, String task) {
        return complete(s, task, null);
    }

    private static MilestoneService.Readiness readiness(Scenario s) {
        return s.bean(MilestoneService.class).readiness(s.projectId(), true).stream()
                .filter(r -> MILESTONE.equals(r.name())).findFirst().orElseThrow();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8728")
    @Test
    @DisplayName("TCM-APP-09: with the gate on, a task whose scope has unmet cases is refused with TESTS_INCOMPLETE and the counts; the "
            + "owner completes it for a reason that is kept with the counts; a met scope completes it, and a failure after that leaves "
            + "the completion; a project with the gate off completes without either")
    void gateRefusesAndWaives(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two", "a::three");
        publish(s, "PASS", "a::one");
        publish(s, "FAIL", "a::two");

        String task = taskIn(s);
        scope(s, task, "a");
        LedgerException refused = Expect.failure(() -> complete(s, task), TransitionCode.TESTS_INCOMPLETE);
        assertThat(refused.args()).first().isEqualTo("task");
        assertThat(refused.args().get(1)).isEqualTo(task);
        assertThat(refused.details()).containsEntry("members", List.of("3")).containsEntry("not_run", List.of("1"))
                .containsEntry("fail", List.of("1")).containsKey("milestone_id");
        assertThat(s.task(task).state().name()).isNotEqualTo("COMPLETED");

        completeAsOwner(s, HistoryEntity.TASK, task, null, "  " + WAIVER + "  ");
        assertThat(s.task(task).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(waivers(s, task)).singleElement().satisfies(w -> {
            assertThat(s.changes(w.historyId()).entries().get("tests_waived").after()).isEqualTo(WAIVER);
            assertThat(w.members()).isEqualTo(3);
            assertThat(w.notRun()).isEqualTo(1);
            assertThat(w.failed()).isEqualTo(1);
            assertThat(w.unmet()).isEqualTo(2);
            assertThat(w.reason()).isEqualTo(WAIVER);
            assertThat(w.toState()).isEqualTo("COMPLETED");
            assertThat(w.milestoneId()).isNotNull();
        });

        String met = taskIn(s);
        scopeOfCase(s, met, "a::one");
        TransitionResult done = complete(s, met);
        assertThat(done.to()).isEqualTo("COMPLETED");
        assertThat(s.changes(done.historyId()).entries()).doesNotContainKey("tests_waived");
        assertThat(waivers(s, met)).isEmpty();
        publish(s, "FAIL", "a::one");
        assertThat(s.task(met).state()).isEqualTo(TaskState.COMPLETED);

        TestRuns.attribute(s, "test_gate", "N");
        String off = taskIn(s);
        scopeOfCase(s, off, "a::two");
        assertThat(complete(s, off).to()).isEqualTo("COMPLETED");
        String offUnscoped = taskIn(s);
        assertThat(complete(s, offUnscoped).to()).isEqualTo("COMPLETED");
        assertThat(waivers(s, offUnscoped)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9999")
    @Test
    @DisplayName("With the gate on, work without a test scope, or whose scope selects no case, is refused on every path until a waiver "
            + "reason is given, and the waiver is kept and listed for the reviewer")
    void workWithoutATestScopeNeedsAWaiverReason(Scenario s) {
        enable(s);
        sync(s, "a::one");
        publish(s, "PASS", "a::one");

        String task = taskIn(s);
        LedgerException refused = Expect.failure(() -> complete(s, task), TransitionCode.TESTS_INCOMPLETE);
        assertThat(refused.args()).containsExactly("task", task, "members=0", "-");
        assertThat(refused.details()).containsEntry("members", List.of("0")).doesNotContainKey("milestone_id");
        assertThat(s.task(task).state()).isNotEqualTo(TaskState.COMPLETED);
        Expect.fails(() -> batchComplete(s, task, null), TransitionCode.TESTS_INCOMPLETE);

        TransitionResult waived = complete(s, task, WAIVER);
        assertThat(waived.to()).isEqualTo("COMPLETED");
        assertThat(s.changes(waived.historyId()).entries().get("tests_waived").after()).isEqualTo(WAIVER);
        assertThat(waivers(s, task))
                .singleElement().satisfies(w -> {
                    assertThat(w.historyId()).isEqualTo(waived.historyId());
                    assertThat(w.milestoneId()).isNull();
                    assertThat(w.members()).isZero();
                    assertThat(w.reason()).isEqualTo(WAIVER);
                });
        assertThat(s.bean(AttentionService.class).attention(AttentionQuery.of(s.projectId(), "DONE_TESTS_WAIVED", null,
                100, null)).items()).extracting(AttentionService.Item::id).containsExactly(task);

        String batched = taskIn(s);
        TransitionResult viaBatch = batchComplete(s, batched, WAIVER);
        assertThat(waivers(s, batched))
                .singleElement().extracting(TestCompletionWaiverRepository.Waiver::historyId)
                .isEqualTo(viaBatch.historyId());

        String delivered = taskIn(s);
        Expect.fails(() -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(delivered, null))),
                TransitionCode.TESTS_INCOMPLETE);
        RecordDeliverableResult recorded = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(delivered, WAIVER)));
        assertThat(waivers(s, delivered)).singleElement().extracting(TestCompletionWaiverRepository.Waiver::historyId)
                .isEqualTo(recorded.transitionHistoryId());

        String nothing = taskIn(s);
        scope(s, nothing, "z");
        LedgerException selectsNothing = Expect.failure(() -> complete(s, nothing), TransitionCode.TESTS_INCOMPLETE);
        assertThat(selectsNothing.args()).containsExactly("task", nothing, "members=0", readiness(s).id());
        assertThat(selectsNothing.details()).containsEntry("milestone_id", List.of(readiness(s).id()));
        TransitionResult emptyWaived = complete(s, nothing, WAIVER);
        assertThat(waivers(s, nothing))
                .singleElement().satisfies(w -> {
                    assertThat(w.historyId()).isEqualTo(emptyWaived.historyId());
                    assertThat(w.milestoneId()).isEqualTo(readiness(s).id());
                    assertThat(w.members()).isZero();
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10000")
    @Test
    @DisplayName("The console refuses to complete work without a test scope until the owner gives a waiver reason, and keeps that reason")
    void theConsoleNeedsTheReasonToo(Scenario s) {
        enable(s);
        ItemStatusService console = s.bean(ItemStatusService.class);
        String task = taskIn(s);

        Expect.fails(() -> console.change(TestOwners.OWNER, Scenario.uuid(), "task", task, s.task(task).version(),
                "COMPLETED", Scenario.REASON, null, null), TransitionCode.TESTS_INCOMPLETE);
        assertThat(s.task(task).state()).isNotEqualTo(TaskState.COMPLETED);

        console.change(TestOwners.OWNER, Scenario.uuid(), "task", task, s.task(task).version(), "COMPLETED",
                Scenario.REASON, null, WAIVER);
        assertThat(s.task(task).state()).isEqualTo(TaskState.COMPLETED);
        assertThat(waivers(s, task))
                .singleElement().satisfies(w -> {
                    assertThat(w.milestoneId()).isNull();
                    assertThat(w.reason()).isEqualTo(WAIVER);
                });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8729")
    @Test
    @DisplayName("TCM-APP-10: a result published before a reviewer returned the work does not count; a new result after the return "
            + "completes it")
    void resultsBeforeReturnDoNotCount(Scenario s) {
        enable(s);
        sync(s, "a::one");
        String task = taskIn(s);
        scope(s, task, "a");
        publish(s, "PASS", "a::one");
        completeAndReturn(s, task);

        LedgerException stale = Expect.failure(() -> complete(s, task), TransitionCode.TESTS_INCOMPLETE);
        assertThat(stale.details()).containsEntry("not_run", List.of("1"));

        later(s);
        publish(s, "PASS", "a::one");
        assertThat(complete(s, task).to()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10285")
    @Test
    @DisplayName("a return that the reviewer undid takes no result away: the scope counts the results from before it again, "
            + "and work that is taken up once more is completed on them")
    void anUndoneReturnTakesNoResultAway(Scenario s) {
        enable(s);
        sync(s, "a::one");
        String task = taskIn(s);
        scope(s, task, "a");
        publish(s, "PASS", "a::one");
        completeAndReturn(s, task);
        assertThat(satisfied(s, task)).as("while the return stands").isFalse();

        later(s);
        String reviewer = s.actorWith("verify");
        TransitionResult undone = s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer,
                s.move("task", task, s.task(task).version(), "COMPLETED", Scenario.EVIDENCE)));
        assertThat(undone.reviewReversal()).isTrue();
        assertThat(satisfied(s, task)).as("once it is undone").isTrue();

        s.bean(TransitionService.class).transition(Scenario.AUTHOR,
                s.move("task", task, s.task(task).version(), "ACTIVE", null));
        assertThat(complete(s, task).to()).isEqualTo("COMPLETED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10255")
    @Test
    @DisplayName("ledger_tests shows the scope of returned work as its completion is judged: a result published before the return is not "
            + "counted, a new one is")
    void theScopeViewCountsAsTheGateDoes(Scenario s) {
        enable(s);
        sync(s, "view::one");
        String task = taskIn(s);
        scope(s, task, "view");
        publish(s, "PASS", "view::one");
        assertThat(satisfied(s, task)).isTrue();
        completeAndReturn(s, task);

        assertThat(satisfied(s, task)).as("after the return").isFalse();

        later(s);
        publish(s, "PASS", "view::one");
        assertThat(satisfied(s, task)).as("after a new result").isTrue();
    }

    /** Whether the scope view of {@code ledger_tests} shows every case of the task as met. */
    private static boolean satisfied(Scenario s, String task) {
        return Objects.requireNonNull(s.bean(TestReadService.class).read(TestRuns.query(s.projectId(), null, null, "links", task), Set.of())
                .tally()).satisfied();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10001")
    @Test
    @DisplayName("after a return a case that passed before it is owed again: the work shows it as dropped when its test is turned off, "
            + "with the gate on or off, and not when it was run again")
    void aReturnedCaseIsShownWhenItsTestIsTurnedOff(Scenario s) {
        enable(s);
        sync(s, "agret::one", "agret::two");
        String task = taskIn(s);
        scope(s, task, "agret");
        publish(s, "PASS", "agret::one", "agret::two");
        completeAndReturn(s, task);
        later(s);
        List<TestInput> oneOff = List.of(TestRuns.test(s, "agret::one", true), TestRuns.test(s, "agret::two", false));

        for (String gate : List.of("Y", "N")) {
            TestRuns.attribute(s, "test_gate", gate);
            TestRuns.sync(s, MILESTONE, oneOff);
            assertThat(TestRuns.dropped(s, "TASK", task)).as("test_gate %s", gate)
                    .containsExactly(TestRuns.caseId(s, "agret::one"));
            sync(s, "agret::one", "agret::two");
            assertThat(TestRuns.dropped(s, "TASK", task)).as("test_gate %s, on again", gate).isEmpty();
        }

        later(s);
        publish(s, "PASS", "agret::one", "agret::two");
        TestRuns.sync(s, MILESTONE, oneOff);
        assertThat(TestRuns.dropped(s, "TASK", task)).isEmpty();
    }

    /** Moves the clock of the test a minute on, so the next write is later than the last. */
    private static void later(Scenario s) {
        s.ctx().clock().set(s.ctx().clock().instant().plusSeconds(60));
    }

    private static void completeAndReturn(Scenario s, String task) {
        complete(s, task);
        later(s);
        String reviewer = s.actorWith("verify");
        TransitionResult returned = s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer,
                s.move("task", task, s.task(task).version(), "ACTIVE", Scenario.EVIDENCE)));
        assertThat(returned.reviewReturn()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8730")
    @ParameterizedTest
    @EnumSource(value = HistoryEntity.class, names = {"ISSUE", "TASK"})
    @DisplayName("TCM-APP-11: the owner gives a reason of its own for the missing verification record and for the unmet cases of an issue "
            + "or a task; one reason does not stand in for the other")
    void theOwnerWaivesEachGateApart(HistoryEntity kind, Scenario s) {
        enable(s);
        s.requireVerification();
        sync(s, "a::one");
        String id = workIn(s, kind, kind == HistoryEntity.ISSUE ? s.issueFields("gated work") : s.taskFields("gated work"));
        if (kind == HistoryEntity.ISSUE) {
            s.deliverOpen(id);
        }
        scope(s, kind, id, "a");
        String before = s.stateOf(kind, id);

        Expect.fails(() -> completeAsOwner(s, kind, id, "no rig for the check", null), TransitionCode.TESTS_INCOMPLETE);
        Expect.fails(() -> completeAsOwner(s, kind, id, null, WAIVER), TransitionCode.VERIFICATION_REQUIRED);
        assertThat(s.stateOf(kind, id)).isEqualTo(before);

        completeAsOwner(s, kind, id, "no rig for the check", WAIVER);
        assertThat(waivers(s, kind, id)).singleElement().satisfies(w -> assertThat(s.changes(w.historyId()).entries())
                .containsKeys("verification_waived", "tests_waived"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10066")
    @Test
    @DisplayName("while a case of the scope is unmet the reason of an agent completes nothing, on a transition, a deliverable marked done "
            + "and a batch")
    void theReasonOfAnAgentMeetsNoCase(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two");
        publish(s, "PASS", "a::one");
        String task = taskIn(s);
        scope(s, task, "a");
        long version = s.task(task).version();

        Expect.fails(() -> complete(s, task, WAIVER), TransitionCode.TESTS_INCOMPLETE);
        Expect.fails(() -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(task, WAIVER))), TransitionCode.TESTS_INCOMPLETE);
        Expect.fails(() -> batchComplete(s, task, WAIVER), TransitionCode.TESTS_INCOMPLETE);

        assertThat(s.task(task).state()).isNotEqualTo(TaskState.COMPLETED);
        assertThat(s.task(task).version()).isEqualTo(version);
        assertThat(waivers(s, task)).isEmpty();
    }

    private static RecordDeliverableCommand deliverable(String task, @Nullable String testsWaiver) {
        return new RecordDeliverableCommand(Scenario.uuid(), "task", task, "code_change", Scenario.ref('g'),
                Scenario.REASON, "repo/e2e", "Deliverable for " + task, null, null, null, true, null,
                testsWaiver, 1L);
    }

    private static TransitionResult batchComplete(Scenario s, String task, @Nullable String testsWaiver) {
        return (TransitionResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Transition("task", task, s.task(task).version(), "COMPLETED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), testsWaiver))).results().getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8731")
    @Test
    @DisplayName("TCM-APP-12: a milestone whose published plan has an unmet case is blocked and refuses to close, even when the owner "
            + "completed its tasks for a reason; a case that is met lets it close; with the gate off the cases do not count")
    void milestoneReadiness(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two");
        String task = taskIn(s);
        scope(s, task, "a");
        publish(s, "PASS", "a::one");
        completeAsOwner(s, HistoryEntity.TASK, task, null, WAIVER);
        String reviewer = s.actorWith("verify");
        s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer,
                s.move("task", task, s.task(task).version(), "VERIFIED", Scenario.EVIDENCE)));

        MilestoneService.Readiness blocked = readiness(s);
        assertThat(blocked.openTasks()).isZero();
        assertThat(blocked.testsUnmet()).isEqualTo(1);
        assertThat(blocked.readinessState()).isEqualTo(MilestoneReadinessState.BLOCKED);
        MilestoneService milestones = s.bean(MilestoneService.class);
        Expect.fails(() -> milestones.changeStatus(s.projectId(), s.readMilestone(blocked.id()), MilestoneStatus.CLOSED,
                TestOwners.OWNER), TransitionCode.MILESTONE_NOT_READY);

        TestRuns.attribute(s, "test_gate", "N");
        assertThat(readiness(s).testsUnmet()).isZero();
        assertThat(readiness(s).readinessState()).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        TestRuns.attribute(s, "test_gate", "Y");
        assertThat(readiness(s).testsUnmet()).isEqualTo(1);

        publish(s, "PASS", "a::two");
        assertThat(readiness(s).testsUnmet()).isZero();
        assertThat(readiness(s).readinessState()).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        assertThat(milestones.changeStatus(s.projectId(), s.readMilestone(blocked.id()), MilestoneStatus.CLOSED, TestOwners.OWNER))
                .isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8732")
    @Test
    @DisplayName("TCM-APP-16: a completion waits for a publication of results that is not committed yet and is decided on its results: a "
            + "failure published at the same time refuses it with TESTS_INCOMPLETE")
    void completionWaitsForAPublication(Scenario s) throws Exception {
        enable(s);
        sync(s, "a::one");
        String task = taskIn(s);
        scope(s, task, "a");
        publish(s, "PASS", "a::one");

        LedgerAppContext ctx = s.ctx();
        HeldTransaction<Boolean> failing = HeldTransaction.start(ctx, () -> {
            publish(s, "FAIL", "a::one");
            return true;
        });
        int holder = failing.awaitHeld();
        Future<TransitionResult> completion = Parallel.start(() -> complete(s, task));
        try {
            LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        } finally {
            failing.release();
        }
        Throwable refused = catchThrowable(() -> completion.get(60, TimeUnit.SECONDS));
        assertThat(refused).as("the completion is decided on the failure").isInstanceOf(ExecutionException.class);
        assertThat(((LedgerException) refused.getCause()).code()).isEqualTo(TransitionCode.TESTS_INCOMPLETE);
        assertThat(s.task(task).state()).isNotEqualTo(TaskState.COMPLETED);
    }

    /** Adds the link of the task that names this case, as the author, in the milestone of its links or its only one. */
    private static void linkCase(Scenario s, String task, String mode, String caseId, @Nullable String milestone) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(s.projectId(), "task",
                task, "add", null, milestone, mode, "CASE", caseId, null, null, Scenario.REASON)));
    }

    private static Map<String, List<String>> refusalOf(Scenario s, String task) {
        Throwable refused = catchThrowable(() -> complete(s, task));
        assertThat(refused).isInstanceOf(TransitionException.class);
        assertThat(((TransitionException) refused).code()).isEqualTo(TransitionCode.TESTS_INCOMPLETE);
        return ((TransitionException) refused).details();
    }

    private static String milestoneId(Scenario s, String name) {
        return s.bean(MilestoneRepository.class).find(s.projectId(), name).orElseThrow().id();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10378")
    @Test
    @DisplayName("a case that a link of the task names but that is not of its milestone keeps the scope unmet as outside, also "
            + "against a reason of the author, and an excluded one does not; linked to the milestone and passed, it lets the task "
            + "complete")
    void aNamedCaseOutsideTheMilestoneKeepsTheScopeUnmet(Scenario s) {
        enable(s);
        TestRuns.attribute(s, "test_gate", "Y");
        sync(s, "o::kept");
        String outside = TestRuns.newCase(s, "o::outside").id();
        String excluded = TestRuns.newCase(s, "o::excluded").id();
        String task = taskIn(s);
        scopeOfCase(s, task, "o::kept");
        linkCase(s, task, "INCLUDE", outside, null);
        linkCase(s, task, "EXCLUDE", excluded, null);
        publish(s, "PASS", "o::kept");

        assertThat(refusalOf(s, task)).containsEntry("outside", List.of(outside))
                .containsEntry("milestone_left", List.of("false")).containsEntry("members", List.of("1"));
        Expect.fails(() -> complete(s, task, WAIVER), TransitionCode.TESTS_INCOMPLETE);

        s.link("test_case_milestone", outside, milestoneId(s, MILESTONE));
        publish(s, "PASS", "o::outside");
        complete(s, task);
        assertThat(s.task(task).state()).isEqualTo(TaskState.COMPLETED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10379")
    @Test
    @DisplayName("a task that left the milestone its links read is not done although its cases passed there, until its links are "
            + "made again in the milestone it is in and met there")
    void aTaskThatLeftTheMilestoneOfItsLinksIsNotDone(Scenario s) {
        enable(s);
        TestRuns.attribute(s, "test_gate", "Y");
        String next = "15.2.0";
        s.ensureMilestone(next);
        sync(s, "m::one");
        publish(s, "PASS", "m::one");
        String task = taskIn(s);
        scopeOfCase(s, task, "m::one");
        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.changeItemLink(s.projectId(), milestoneId(s, next), HistoryEntity.TASK, task, true);
        milestones.changeItemLink(s.projectId(), milestoneId(s, MILESTONE), HistoryEntity.TASK, task, false);

        assertThat(refusalOf(s, task)).containsEntry("milestone_left", List.of("true")).containsEntry("outside", List.of());

        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestLink(s.projectId(), "task",
                task, "remove", null, null, null, null, null, null, 1, Scenario.REASON)));
        TestRuns.sync(s, next, "m::one");
        linkCase(s, task, "INCLUDE", TestRuns.caseId(s, "m::one"), next);
        assertThat(refusalOf(s, task)).containsEntry("milestone_left", List.of("false"));
        TestRuns.publish(s, next, "PASS", "m::one");
        complete(s, task);
        assertThat(s.task(task).state()).isEqualTo(TaskState.COMPLETED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10490")
    @Test
    @DisplayName("a named case that was retired after it was met keeps no task from completing and is listed as retired, and a "
            + "task whose links name only retired cases, also one that left their milestone, is completed with a reason of the author")
    void aRetiredNamedCaseKeepsNothingFromCompleting(Scenario s) {
        enable(s);
        TestRuns.attribute(s, "test_gate", "Y");
        String next = "15.2.0";
        s.ensureMilestone(next);
        sync(s, "r::kept", "r::retired", "r::gone");
        publish(s, "PASS", "r::kept", "r::retired", "r::gone");
        String retired = TestRuns.caseId(s, "r::retired");
        String gone = TestRuns.caseId(s, "r::gone");
        String kept = taskIn(s);
        scopeOfCase(s, kept, "r::kept");
        linkCase(s, kept, "INCLUDE", retired, null);
        String emptied = taskIn(s);
        linkCase(s, emptied, "INCLUDE", gone, null);
        retire(s, retired);
        retire(s, gone);

        complete(s, kept);
        assertThat(s.task(kept).state()).isEqualTo(TaskState.COMPLETED);

        MilestoneService milestones = s.bean(MilestoneService.class);
        milestones.changeItemLink(s.projectId(), milestoneId(s, next), HistoryEntity.TASK, emptied, true);
        milestones.changeItemLink(s.projectId(), milestoneId(s, MILESTONE), HistoryEntity.TASK, emptied, false);
        assertThat(refusalOf(s, emptied)).containsEntry("retired", List.of(gone)).containsEntry("outside", List.of())
                .containsEntry("milestone_left", List.of("true"));
        complete(s, emptied, WAIVER);
        assertThat(s.task(emptied).state()).isEqualTo(TaskState.COMPLETED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10497")
    @Test
    @DisplayName("a named case outside the scope that is retired before it was met is kept as dropped, the task "
            + "still needs a reason when no other case is left, and the case brought back is outside again")
    void aNamedCaseRetiredUnmetIsKeptAsDropped(Scenario s) {
        enable(s);
        TestRuns.attribute(s, "test_gate", "Y");
        String outside = TestRuns.newCase(s, "d::outside").id();
        String task = taskIn(s);
        linkCase(s, task, "INCLUDE", outside, null);
        assertThat(refusalOf(s, task)).containsEntry("outside", List.of(outside));

        retire(s, outside);

        assertThat(s.bean(TestScopeDropRepository.class)
                .ofOwner(new TestScopeRepository.Owner("TASK", task), s.projectId()))
                .extracting(TestScopeDropRepository.Drop::caseId).containsExactly(outside);
        assertThat(refusalOf(s, task)).containsEntry("retired", List.of(outside)).containsEntry("outside", List.of());

        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                outside, 1L, null, null, null, null, null, null, null, null, null, null, null, null, "ACTIVE", null, null,
                Scenario.REASON));
        assertThat(refusalOf(s, task)).containsEntry("outside", List.of(outside));
        retire(s, outside, 2L);
        complete(s, task, WAIVER);
        assertThat(s.task(task).state()).isEqualTo(TaskState.COMPLETED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10498")
    @Test
    @DisplayName("a scope whose only link takes a case out names no case: retiring that case drops nothing and the "
            + "task is completed "
            + "with a reason of the author")
    void aScopeOfAnExclusionOnlyNamesNoCase(Scenario s) {
        enable(s);
        TestRuns.attribute(s, "test_gate", "Y");
        sync(s, "x::out");
        String excluded = TestRuns.caseId(s, "x::out");
        String task = taskIn(s);
        linkCase(s, task, "EXCLUDE", excluded, null);

        retire(s, excluded);

        assertThat(s.bean(TestScopeDropRepository.class)
                .ofOwner(new TestScopeRepository.Owner("TASK", task), s.projectId())).isEmpty();
        assertThat(refusalOf(s, task)).containsEntry("retired", List.of()).containsEntry("outside", List.of());
        complete(s, task, WAIVER);
        assertThat(s.task(task).state()).isEqualTo(TaskState.COMPLETED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10499")
    @Test
    @DisplayName("the card of a task lists its named retired cases also when the test gate of the project is off")
    void theCardListsRetiredCasesWithTheGateOff(Scenario s) {
        enable(s);
        TestRuns.attribute(s, "test_gate", "N");
        sync(s, "g::retired");
        String retired = TestRuns.caseId(s, "g::retired");
        String task = taskIn(s);
        linkCase(s, task, "INCLUDE", retired, null);
        retire(s, retired);

        TestsCards.TestsCardView card = (TestsCards.TestsCardView) Objects.requireNonNull(
                s.bean(DetailScreens.class).task(task).attributes().get("testsCard"));

        assertThat(card.retired()).containsExactly(retired);
        assertThat(card.blocks()).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10811")
    @Test
    @DisplayName("the card of a returned task counts no result from before the return, and counts a new one")
    void theCardCountsAsTheGateDoesAfterAReturn(Scenario s) {
        enable(s);
        TestRuns.attribute(s, "test_gate", "Y");
        sync(s, "card::one");
        String one = TestRuns.caseId(s, "card::one");
        String task = taskIn(s);
        scope(s, task, "card");
        publish(s, "PASS", "card::one");
        completeAndReturn(s, task);

        TestsCards.TestsCardView returned = card(s, task);

        assertThat(returned.met()).isZero();
        assertThat(returned.unmet()).isEqualTo(1);
        assertThat(returned.blocks()).isTrue();
        assertThat(returned.unmetCases()).containsExactly(new TestsCards.ScopeCaseView(one, "card::one", "NOT_RUN"));

        later(s);
        publish(s, "PASS", "card::one");
        TestsCards.TestsCardView again = card(s, task);

        assertThat(again.met()).isEqualTo(1);
        assertThat(again.blocks()).isFalse();
        assertThat(again.metCases()).containsExactly(new TestsCards.ScopeCaseView(one, "card::one", "MET"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10818")
    @Test
    @DisplayName("the card of a task holds the first cases of a long scope, and the rest is read part by part in the same order")
    void theCardHoldsTheFirstCasesAndTheRestIsRead(Scenario s) {
        enable(s);
        String[] tests = IntStream.range(0, 30).mapToObj(i -> "many::t" + (100 + i)).toArray(String[]::new);
        sync(s, tests);
        String task = taskIn(s);
        scope(s, task, "many");

        TestsCards.TestsCardView card = card(s, task);
        List<TestsCards.ScopeCaseView> rest =
                s.bean(DetailScreens.class).scopeCases(HistoryEntity.TASK, task, false, card.unmetCases().size());

        assertThat(card.unmet()).isEqualTo(30);
        assertThat(card.unmetCases()).hasSize(25);
        assertThat(Stream.concat(card.unmetCases().stream(), rest.stream()).map(TestsCards.ScopeCaseView::caseId))
                .hasSize(30).doesNotHaveDuplicates()
                .isSortedAccordingTo(IdOrder.BY_NUMBER);
        assertThat(s.bean(DetailScreens.class).scopeCases(HistoryEntity.TASK, task, true, 0)).isEmpty();
        assertThat(s.bean(DetailScreens.class).scopeCases(HistoryEntity.TASK, "no-such-task", false, 0)).isEmpty();
    }

    private static TestsCards.TestsCardView card(Scenario s, String task) {
        return (TestsCards.TestsCardView) Objects.requireNonNull(
                s.bean(DetailScreens.class).task(task).attributes().get("testsCard"));
    }

    private static void retire(Scenario s, String caseId, long version) {
        s.bean(TestSyncService.class).saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(Scenario.uuid(), s.projectId(),
                caseId, version, null, null, null, null, null, null, null, null, null, null, null, null, "RETIRED", null,
                null, Scenario.REASON));
    }

    private static void retire(Scenario s, String caseId) {
        retire(s, caseId, 0L);
    }
}
