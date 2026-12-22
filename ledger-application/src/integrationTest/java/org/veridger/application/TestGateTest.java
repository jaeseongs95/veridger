// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ItemStatusService;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.read.AttentionService;
import org.veridger.application.read.AttentionService.AttentionQuery;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.LinkCommand;
import org.veridger.application.write.LinkService;
import org.veridger.application.write.RecordDeliverableCommand;
import org.veridger.application.write.RecordDeliverableService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestCaseSaveCommand;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.TransitionService;
import org.veridger.application.write.WriteResult.RecordDeliverableResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.domain.error.LedgerException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.DeliverableTarget;
import org.veridger.domain.rule.MilestoneReadinessState;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TaskState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.testing.database.LockWaits;
import org.veridger.testing.TestOwners;

/**
 * The test gate of a completion: a task or issue completes only when it has a test scope and every case of the scope is met
 * (after the last return by a reviewer), or with {@code tests_waived_reason}, which is kept with the counts it was decided on;
 * and a milestone whose published plan has an unmet case is not ready to close.
 */
@LedgerServiceTest
class TestGateTest {

    private static final String MILESTONE = "15.1.0";
    private static final String WAIVER = "The two cases need the hardware rig, which is offline this week.";
    private static final String VERIFICATION_WAIVER = "no rig for the check";

    private static void enable(Scenario s) {
        attribute(s, "test_cases", "Y");
        s.ensureMilestone(MILESTONE);
        s.grant(Scenario.AUTHOR, s.projectId(), "test_sync", "test_upload", "test_scope");
        s.grant(Scenario.REVIEWER, s.projectId(), "test_review");
    }

    private static void attribute(Scenario s, String code, String value) {
        s.bean(ProjectAttributeService.class).set(s.projectId(), List.of(new ProjectAttrInput(code, List.of(value), null)),
                null, TestOwners.OWNER);
    }

    private static String taskIn(Scenario s) {
        return s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("gated work")), Scenario.REASON, MILESTONE)).id();
    }

    private static CaseInput tc(String key) {
        return new CaseInput("UNIT", key, key, "Verify " + key, null, null, null, null, "junit", null, null, null);
    }

    private static void sync(Scenario s, String... keys) {
        s.bean(TestSyncService.class).sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, null, null, Stream.of(keys).map(TestGateTest::tc).toList(),
                List.of(), "commit abc", Scenario.REASON));
    }

    private static void publish(Scenario s, String outcome, String... keys) {
        List<ResultInput> results = Stream.of(keys)
                .map(k -> new ResultInput(null, k, outcome, null, null, 5L, null)).toList();
        s.bean(TestSyncService.class).results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE, null, "linux", results, Scenario.REASON));
    }

    private static void scope(Scenario s, String task, String prefix) {
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestScope(
                s.projectId(), "task", task, "add", null, null, null, "PREFIX", prefix, null, Scenario.REASON)));
    }

    private static TransitionResult complete(Scenario s, String task, @Nullable String verificationWaiver,
            @Nullable String testsWaiver) {
        return s.bean(TransitionService.class).transition(Scenario.AUTHOR, new TransitionCommand(Scenario.uuid(), "task",
                task, s.task(task).version(), "COMPLETED", Scenario.REASON, Scenario.EVIDENCE, null, null,
                s.archivedAttachment(Scenario.AUTHOR), verificationWaiver, testsWaiver));
    }

    private static TransitionResult complete(Scenario s, String task) {
        return complete(s, task, null, null);
    }

    private static MilestoneRepository.Readiness readiness(Scenario s) {
        return s.bean(MilestoneRepository.class).readiness(s.projectId(), true).stream()
                .filter(r -> MILESTONE.equals(r.name())).findFirst().orElseThrow();
    }

    @Test
    @DisplayName("TCM-APP-09: with the gate on, a task whose scope has unmet cases is refused with TESTS_INCOMPLETE and the counts; a reason completes it and keeps the counts with the waiver; a met scope completes it; a project with the gate off completes without either")
    void gateRefusesAndWaives(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two", "a::three");
        publish(s, "PASS", "a::one");
        publish(s, "FAIL", "a::two");

        String task = taskIn(s);
        scope(s, task, "a::");
        LedgerException refused = Expect.failure(() -> complete(s, task), TransitionCode.TESTS_INCOMPLETE);
        assertThat(refused.args()).first().isEqualTo("task");
        assertThat(refused.args().get(1)).isEqualTo(task);
        assertThat(refused.details()).containsEntry("members", List.of("3")).containsEntry("not_run", List.of("1"))
                .containsEntry("fail", List.of("1")).containsKey("milestone_id");
        assertThat(s.task(task).state().name()).isNotEqualTo("COMPLETED");

        TransitionResult waived = complete(s, task, null, "  " + WAIVER + "  ");
        assertThat(waived.to()).isEqualTo("COMPLETED");
        assertThat(s.changes(waived.historyId()).entries().get("tests_waived").after()).isEqualTo(WAIVER);
        List<TestCompletionWaiverRepository.Waiver> kept = s.bean(TestCompletionWaiverRepository.class)
                .ofTarget(DeliverableTarget.TASK, task);
        assertThat(kept).singleElement().satisfies(w -> {
            assertThat(w.historyId()).isEqualTo(waived.historyId());
            assertThat(w.members()).isEqualTo(3);
            assertThat(w.notRun()).isEqualTo(1);
            assertThat(w.failed()).isEqualTo(1);
            assertThat(w.unmet()).isEqualTo(2);
            assertThat(w.reason()).isEqualTo(WAIVER);
            assertThat(w.toState()).isEqualTo("COMPLETED");
            assertThat(w.milestoneId()).isNotNull();
        });

        String met = taskIn(s);
        scope(s, met, "a::one");
        TransitionResult done = complete(s, met);
        assertThat(done.to()).isEqualTo("COMPLETED");
        assertThat(s.changes(done.historyId()).entries()).doesNotContainKey("tests_waived");
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.TASK, met)).isEmpty();

        attribute(s, "test_gate", "N");
        String off = taskIn(s);
        scope(s, off, "a::two");
        assertThat(complete(s, off).to()).isEqualTo("COMPLETED");
        String offUnscoped = taskIn(s);
        assertThat(complete(s, offUnscoped).to()).isEqualTo("COMPLETED");
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.TASK, offUnscoped)).isEmpty();
    }

    @Test
    @DisplayName("With the gate on, work without a test scope, or whose scope selects no case, is refused on every path until a waiver reason is given, and the waiver is kept and listed for the reviewer")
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

        TransitionResult waived = complete(s, task, null, WAIVER);
        assertThat(waived.to()).isEqualTo("COMPLETED");
        assertThat(s.changes(waived.historyId()).entries().get("tests_waived").after()).isEqualTo(WAIVER);
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.TASK, task))
                .singleElement().satisfies(w -> {
                    assertThat(w.historyId()).isEqualTo(waived.historyId());
                    assertThat(w.milestoneId()).isNull();
                    assertThat(w.members()).isZero();
                    assertThat(w.reason()).isEqualTo(WAIVER);
                });
        assertThat(s.bean(AttentionService.class).attention(new AttentionQuery(s.projectId(), "DONE_TESTS_WAIVED", null,
                100, null)).items()).extracting(AttentionService.Item::id).containsExactly(task);

        String batched = taskIn(s);
        TransitionResult viaBatch = batchComplete(s, batched, WAIVER);
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.TASK, batched))
                .singleElement().extracting(TestCompletionWaiverRepository.Waiver::historyId)
                .isEqualTo(viaBatch.historyId());

        String delivered = taskIn(s);
        Expect.fails(() -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(delivered, null))),
                TransitionCode.TESTS_INCOMPLETE);

        String nothing = taskIn(s);
        scope(s, nothing, "z::");
        LedgerException selectsNothing = Expect.failure(() -> complete(s, nothing), TransitionCode.TESTS_INCOMPLETE);
        assertThat(selectsNothing.args()).containsExactly("task", nothing, "members=0", readiness(s).id());
        assertThat(selectsNothing.details()).containsEntry("milestone_id", List.of(readiness(s).id()));
        TransitionResult emptyWaived = complete(s, nothing, null, WAIVER);
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.TASK, nothing))
                .singleElement().satisfies(w -> {
                    assertThat(w.historyId()).isEqualTo(emptyWaived.historyId());
                    assertThat(w.milestoneId()).isEqualTo(readiness(s).id());
                    assertThat(w.members()).isZero();
                });
    }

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
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.TASK, task))
                .singleElement().satisfies(w -> {
                    assertThat(w.milestoneId()).isNull();
                    assertThat(w.reason()).isEqualTo(WAIVER);
                });
    }

    @Test
    @DisplayName("TCM-APP-10: a result published before a reviewer returned the work does not count; a new result after the return completes it")
    void resultsBeforeReturnDoNotCount(Scenario s) {
        enable(s);
        sync(s, "a::one");
        String task = taskIn(s);
        scope(s, task, "a::");
        publish(s, "PASS", "a::one");
        completeAndReturn(s, task);

        LedgerException stale = Expect.failure(() -> complete(s, task), TransitionCode.TESTS_INCOMPLETE);
        assertThat(stale.details()).containsEntry("not_run", List.of("1"));

        later(s);
        publish(s, "PASS", "a::one");
        assertThat(complete(s, task).to()).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("a post-return test_ref mutation (even when TAG scope still matches) and unlink are blocked until the case is re-run after return")
    void postReturnTestRefMutationAndUnlinkAreBlockedUntilRerun(Scenario s) {
        enable(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        LinkService links = s.bean(LinkService.class);
        String msId = readiness(s).id();

        var c1 = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Tagged case one", "Verify post-return guard",
                null, null, null, "P1", "agret::one", "junit", "src/AgRetOneTest.java", List.of("ag-ret"), null,
                List.of(msId), null, Scenario.REASON));
        sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), null, null, "UNIT", "Tagged case two", "Keeps scope non-empty",
                null, null, null, "P1", "agret::two", "junit", "src/AgRetTwoTest.java", List.of("ag-ret"), null,
                List.of(msId), null, Scenario.REASON));

        String task = taskIn(s);
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(new BatchOpInput.TestScope(
                s.projectId(), "task", task, "add", msId, null, "INCLUDE", "TAG", "ag-ret", null, Scenario.REASON)));

        publish(s, "PASS", "agret::one", "agret::two");
        completeAndReturn(s, task);

        later(s);
        // With test_gate=Y, pre-return PASS does not allow test_ref mutation or unlink
        var refWhileGated = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null, null,
                "agret::evaded", null, null, List.of("ag-ret"), null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refWhileGated).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        var unlinkWhileGated = Expect.failure(() -> links.link(Scenario.AUTHOR, new LinkCommand(
                Scenario.uuid(), "test_case_milestone", c1.id(), msId, Scenario.REASON, true)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(unlinkWhileGated).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        // Even with test_gate=N and TAG scope still matching (keeps == true), checkSingleCaseReduction blocks test_ref mutation
        attribute(s, "test_gate", "N");
        var refWhileUngated = Expect.failure(() -> sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null, null,
                "agret::evaded", null, null, List.of("ag-ret"), null, null, null, Scenario.REASON)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(refWhileUngated).reason()).isEqualTo(ValidationReason.TEST_SCOPE_REDUCED);
        assertThat(caseRepo.findCase(s.projectId(), c1.id()).orElseThrow().testRef()).isEqualTo("agret::one");

        // Re-running after return unlocks test_ref mutation while resetting standing to NOT_RUN for the new ref
        attribute(s, "test_gate", "Y");
        later(s);
        publish(s, "PASS", "agret::one", "agret::two");
        var renamed = sync.saveCase(Scenario.AUTHOR, new TestCaseSaveCommand(
                Scenario.uuid(), s.projectId(), c1.id(), c1.version(), null, null, null, null, null, null, null,
                "agret::renamed", null, null, List.of("ag-ret"), null, null, null, Scenario.REASON));
        assertThat(renamed.version()).isEqualTo(c1.version() + 1L);
        assertThat(s.bean(TestStandings.class).of(s.projectId(), msId).get(c1.id())).isEqualTo(TestStanding.NOT_RUN);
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

    @Test
    @DisplayName("TCM-APP-11: the verification gate and the test gate are waived apart, on a transition, a deliverable marked done and a batch; the waiver of a batch refers to its history row")
    void bothGatesOnEveryPath(Scenario s) {
        enable(s);
        s.requireVerification();
        sync(s, "a::one");
        String task = taskIn(s);
        scope(s, task, "a::");

        Expect.fails(() -> complete(s, task, "no rig for the check", null), TransitionCode.TESTS_INCOMPLETE);
        Expect.fails(() -> complete(s, task, null, WAIVER), TransitionCode.VERIFICATION_REQUIRED);
        TransitionResult both = complete(s, task, "no rig for the check", WAIVER);
        assertThat(s.changes(both.historyId()).entries()).containsKeys("verification_waived", "tests_waived");

        String delivered = taskIn(s);
        scope(s, delivered, "a::");
        Expect.fails(() -> s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(delivered, null))),
                TransitionCode.TESTS_INCOMPLETE);
        RecordDeliverableResult recorded = s.bean(RecordDeliverableService.class).recordDeliverable(Scenario.AUTHOR,
                s.withEvidence(Scenario.AUTHOR, deliverable(delivered, WAIVER)));
        assertThat(s.task(delivered).state().name()).isEqualTo("COMPLETED");
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.TASK, delivered))
                .singleElement().extracting(TestCompletionWaiverRepository.Waiver::historyId)
                .isEqualTo(recorded.transitionHistoryId());

        String batched = taskIn(s);
        scope(s, batched, "a::");
        Expect.fails(() -> batchComplete(s, batched, null), TransitionCode.TESTS_INCOMPLETE);
        TransitionResult viaBatch = batchComplete(s, batched, WAIVER);
        assertThat(s.task(batched).state().name()).isEqualTo("COMPLETED");
        assertThat(s.bean(TestCompletionWaiverRepository.class).ofTarget(DeliverableTarget.TASK, batched))
                .singleElement().extracting(TestCompletionWaiverRepository.Waiver::historyId)
                .isEqualTo(viaBatch.historyId());
    }

    private static RecordDeliverableCommand deliverable(String task, @Nullable String testsWaiver) {
        return new RecordDeliverableCommand(Scenario.uuid(), "task", task, "code_change", Scenario.ref('g'),
                Scenario.REASON, "repo/e2e", "Deliverable for " + task, null, null, null, true, null,
                VERIFICATION_WAIVER, testsWaiver);
    }

    private static TransitionResult batchComplete(Scenario s, String task, @Nullable String testsWaiver) {
        return (TransitionResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.Transition("task", task, s.task(task).version(), "COMPLETED", Scenario.REASON,
                        Scenario.EVIDENCE, null, null, s.archivedAttachment(Scenario.AUTHOR), "no rig for the check",
                        testsWaiver))).results().getFirst();
    }

    @Test
    @DisplayName("TCM-APP-12: a milestone whose published plan has an unmet case is blocked and refuses to close, even when its tasks were completed with a waiver reason; a case met or waived by a reviewer lets it close; with the gate off the cases do not count")
    void milestoneReadiness(Scenario s) {
        enable(s);
        sync(s, "a::one", "a::two");
        String task = taskIn(s);
        scope(s, task, "a::");
        publish(s, "PASS", "a::one");
        complete(s, task, null, WAIVER);
        String reviewer = s.actorWith("verify");
        s.bean(ReviewService.class).review(reviewer, s.withEvidence(reviewer,
                s.move("task", task, s.task(task).version(), "VERIFIED", Scenario.EVIDENCE)));

        MilestoneRepository.Readiness blocked = readiness(s);
        assertThat(blocked.openTasks()).isZero();
        assertThat(blocked.testsUnmet()).isEqualTo(1);
        assertThat(blocked.readinessState()).isEqualTo(MilestoneReadinessState.BLOCKED);
        MilestoneService milestones = s.bean(MilestoneService.class);
        Expect.fails(() -> milestones.changeStatus(s.projectId(), blocked.id(), MilestoneStatus.CLOSED, false,
                TestOwners.OWNER), TransitionCode.MILESTONE_NOT_READY);

        attribute(s, "test_gate", "N");
        assertThat(readiness(s).testsUnmet()).isZero();
        assertThat(readiness(s).readinessState()).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        attribute(s, "test_gate", "Y");
        assertThat(readiness(s).testsUnmet()).isEqualTo(1);

        TestWaiverResult asked = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, "a::two", "NOT_RUN",
                        null, null, "the rig is offline"))).results().getFirst();
        s.bean(ReviewService.class).review(Scenario.REVIEWER, new TransitionCommand(Scenario.uuid(), "test_waiver",
                asked.waiverId(), asked.version(), "APPROVED", Scenario.REASON, null, null, null));

        assertThat(readiness(s).testsUnmet()).isZero();
        assertThat(readiness(s).readinessState()).isEqualTo(MilestoneReadinessState.READY_TO_CLOSE);
        assertThat(milestones.changeStatus(s.projectId(), blocked.id(), MilestoneStatus.CLOSED, false, TestOwners.OWNER))
                .isTrue();
    }

    @Test
    @DisplayName("TCM-APP-16: a completion waits for a publication of results that is not committed yet and is decided on its results: a failure published at the same time refuses it with TESTS_INCOMPLETE")
    void completionWaitsForAPublication(Scenario s) throws Exception {
        enable(s);
        sync(s, "a::one");
        String task = taskIn(s);
        scope(s, task, "a::");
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

    @Test
    @DisplayName("TCM-APP-17: a publication of results waits for a completion that is not committed yet, so its failure is a result after the completion; completions and publications of one milestone at the same time end in no deadlock")
    void publicationWaitsForACompletion(Scenario s) throws Exception {
        enable(s);
        sync(s, "a::one");
        String task = taskIn(s);
        scope(s, task, "a::");
        publish(s, "PASS", "a::one");

        LedgerAppContext ctx = s.ctx();
        HeldTransaction<TransitionResult> completing = HeldTransaction.start(ctx, () -> complete(s, task));
        int holder = completing.awaitHeld();
        Future<Boolean> failing = Parallel.start(() -> {
            publish(s, "FAIL", "a::one");
            return true;
        });
        try {
            LockWaits.awaitWaitingFor(ctx.jdbc(), holder);
        } finally {
            completing.release();
        }
        assertThat(failing.get(60, TimeUnit.SECONDS)).isTrue();
        assertThat(s.task(task).state()).isEqualTo(TaskState.COMPLETED);

        for (int round = 0; round < 8; round++) {
            String other = taskIn(s);
            scope(s, other, "a::");
            publish(s, "PASS", "a::one");
            List<Parallel.Outcome<Object>> outcomes = Parallel.all(List.of(() -> {
                publish(s, "FAIL", "a::one");
                return "published";
            }, () -> complete(s, other)));
            assertThat(outcomes.get(0).failure()).as("the publication of round %d", round).isNull();
            Throwable completion = outcomes.get(1).failure();
            if (completion != null) {
                assertThat(((LedgerException) completion).code()).as("round %d", round)
                        .isEqualTo(TransitionCode.TESTS_INCOMPLETE);
            }
        }
    }
}
