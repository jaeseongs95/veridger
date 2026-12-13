// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.MilestoneService;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.support.Expect;
import org.veridger.application.support.Fields;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Scenario;
import org.veridger.application.tests.TestStandings;
import org.veridger.application.write.BatchOpInput;
import org.veridger.application.write.BatchService;
import org.veridger.application.write.ConsoleTestCaseOperation;
import org.veridger.application.write.ConsoleTestCaseOperation.ManualCaseCommand;
import org.veridger.application.write.ConsoleTestCaseOperation.ManualCaseResult;
import org.veridger.application.write.ConsoleTestService;
import org.veridger.application.write.ConsoleTransitionService;
import org.veridger.application.write.ReviewService;
import org.veridger.application.write.SaveCommand;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.TestResultsCommand;
import org.veridger.application.write.TestResultsCommand.ResultInput;
import org.veridger.application.write.TestSyncCommand;
import org.veridger.application.write.TestSyncCommand.CaseInput;
import org.veridger.application.write.TestSyncService;
import org.veridger.application.write.TransitionCommand;
import org.veridger.application.write.WriteResult.TestSyncResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.TestPlanRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.model.ProjectAttrInput;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.testing.TestOwners;

/**
 * Console mutations and scoped standings for the "Tests & Verifications" console: manual test case creation
 * (catalog-only and milestone-included), owner reviewer decisions on HELD plan revisions and case waivers (while
 * preserving MCP agent SAME_SESSION and TEST_REVIEW enforcement), and keyset unmet preview including flaky/unstable
 * detection.
 */
@LedgerServiceTest
class ConsoleTestServiceTest {

    private static final String MILESTONE = "15.1.0";
    private static final String OWNER_REASON = "Approved by the owner at the admin console";

    private static String enableWithMilestone(Scenario s) {
        s.bean(ProjectAttributeService.class).set(s.projectId(),
                List.of(new ProjectAttrInput("test_cases", List.of("Y"), null)), null, TestOwners.OWNER);
        s.grant(Scenario.AUTHOR, s.projectId(), "issue", "spec", "task", "deliverable", "verify",
                "test_sync", "test_upload", "test_scope");
        s.ensureMilestone(MILESTONE);
        return s.bean(MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> MILESTONE.equals(m.name())).findFirst().orElseThrow().id();
    }

    private static CaseInput tc(String key) {
        return new CaseInput(key, "junit", null, null, null, null);
    }

    @Test
    @DisplayName("Manual case creation supports catalog-only and milestone-plan modes, validates keys, and refuses duplicates or disabled projects")
    void manualCaseCreation(Scenario s) {
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestPlanRepository plans = s.bean(TestPlanRepository.class);
        HistoryRepository history = s.bean(HistoryRepository.class);

        // Disabled project is refused
        Expect.failure(() -> console.addManualCase(TestOwners.OWNER,
                new ManualCaseCommand(s.projectId(), "suite::disabled", "junit", null, null, null, null)),
                TransitionCode.TESTS_DISABLED);

        String milestoneId = enableWithMilestone(s);

        // Catalog-only registration sets firstRevId = MANUAL and normalizes/sorts tags
        ManualCaseResult catalogOnly = console.addManualCase(TestOwners.OWNER,
                new ManualCaseCommand(s.projectId(), "  manual::catalog_case  ", "junit", "Catalog Case",
                        "src/test/ManualTest.java", "regression, smoke, smoke", null));
        assertThat(catalogOnly.milestoneId()).isNull();
        assertThat(catalogOnly.revId()).isNull();
        TestPlanRepository.Case stored = plans.findCase(catalogOnly.caseId()).orElseThrow();
        assertThat(stored.caseKey()).isEqualTo("manual::catalog_case");
        assertThat(stored.firstRevId()).isEqualTo(ConsoleTestCaseOperation.MANUAL_FIRST_REV);
        assertThat(stored.tags()).isEqualTo("regression,smoke");
        assertThat(history.findByEntityAndEntityIdOrderById(HistoryEntity.TEST_CASE, catalogOnly.caseId()))
                .singleElement().satisfies(h -> assertThat(h.evidenceUri()).startsWith(ConsoleTransitionService.EVIDENCE_PREFIX));

        // Duplicate key refused
        Expect.failure(() -> console.addManualCase(TestOwners.OWNER,
                new ManualCaseCommand(s.projectId(), "manual::catalog_case", "junit", null, null, null, null)),
                ConflictCode.DUPLICATE_KEY);

        // Key naming a ledger id is refused
        var ledgerIdErr = Expect.failure(() -> console.addManualCase(TestOwners.OWNER,
                new ManualCaseCommand(s.projectId(), "manual::" + s.code() + "-I-0001", null, null, null, null, null)),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(ledgerIdErr).reason()).isEqualTo(ValidationReason.TEST_KEY_LEDGER_ID);

        // Registration with active milestone publishes a new head revision adding the case
        ManualCaseResult planned = console.addManualCase(TestOwners.OWNER,
                new ManualCaseCommand(s.projectId(), "manual::planned_case", "pytest", "Planned Case", null, null,
                        milestoneId));
        assertThat(planned.milestoneId()).isEqualTo(milestoneId);
        assertThat(planned.revId()).isNotNull();
        TestPlanRepository.Head head = plans.head(s.projectId(), milestoneId).orElseThrow();
        assertThat(head.headRevId()).isEqualTo(planned.revId());
        assertThat(plans.members(planned.revId())).containsOnlyKeys(planned.caseId());
        assertThat(s.bean(TestRunRepository.class).summary(s.projectId(), milestoneId).orElseThrow().notRun())
                .isEqualTo(1);

        // Second manual addition to the same milestone preserves prior members
        ManualCaseResult second = console.addManualCase(TestOwners.OWNER,
                new ManualCaseCommand(s.projectId(), "manual::planned_case_2", "pytest", null, null, null, milestoneId));
        assertThat(plans.members(second.revId())).containsOnlyKeys(planned.caseId(), second.caseId());

        // Closed milestone refuses new manual plan revision
        s.bean(MilestoneService.class).changeStatus(s.projectId(), milestoneId, MilestoneStatus.CLOSED, true,
                TestOwners.OWNER);
        Expect.failure(() -> console.addManualCase(TestOwners.OWNER,
                new ManualCaseCommand(s.projectId(), "manual::closed_case", null, null, null, null, milestoneId)),
                TransitionCode.MILESTONE_NOT_ACTIVE);
    }

    @Test
    @DisplayName("Console owner approves and abandons HELD revisions and decides case waivers while MCP agent rules stay enforced")
    void consoleReviewDecisionsAndAgentEnforcement(Scenario s) {
        String milestoneId = enableWithMilestone(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestPlanRepository plans = s.bean(TestPlanRepository.class);
        TestWaiverRepository waivers = s.bean(TestWaiverRepository.class);
        HistoryRepository history = s.bean(HistoryRepository.class);

        sync.sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null, MILESTONE,
                List.of(tc("s::a"), tc("s::b"), tc("s::c")), List.of(), "c1", Scenario.REASON));
        // Turning off a case triggers HELD
        TestSyncResult held = sync.sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE,
                List.of(tc("s::a"), new CaseInput("s::b", "junit", null, null, null, true), tc("s::c")),
                List.of(), "c2", Scenario.REASON));
        assertThat(held.state()).isEqualTo("HELD");
        assertThat(plans.pendingHeldCount(s.projectId(), milestoneId)).isEqualTo(1);

        long headVersion = plans.head(s.projectId(), milestoneId).orElseThrow().version();

        // Agent same-session review is still refused over MCP
        s.grant(Scenario.AUTHOR, s.projectId(), "issue", "spec", "task", "deliverable", "verify",
                "test_sync", "test_upload", "test_scope", "test_review");
        Expect.failure(() -> s.bean(ReviewService.class).review(Scenario.AUTHOR,
                new TransitionCommand(UUID.randomUUID().toString(), "test_plan", held.revisionId(), headVersion,
                        "PUBLISHED", Scenario.REASON, null, null, null)),
                TransitionCode.SAME_SESSION);

        // Stale version rejected on console too
        Expect.failure(() -> console.decidePlan(TestOwners.OWNER, null, held.revisionId(), "PUBLISHED",
                headVersion + 99, OWNER_REASON), ConflictCode.VERSION_CONFLICT);

        // Owner approves & publishes HELD revision at the console
        TransitionResult published = console.decidePlan(TestOwners.OWNER, null, held.revisionId(), "PUBLISHED",
                headVersion, OWNER_REASON);
        assertThat(published.to()).isEqualTo("PUBLISHED");
        assertThat(published.login()).isEqualTo("ledger_reviewer");
        assertThat(plans.head(s.projectId(), milestoneId).orElseThrow().headRevId()).isEqualTo(held.revisionId());
        assertThat(plans.pendingHeldCount(s.projectId(), milestoneId)).isZero();
        HistoryEntry planHistory = history.findByEntityAndEntityIdOrderById(HistoryEntity.TEST_PLAN, held.revisionId())
                .getLast();
        assertThat(planHistory.evidenceUri()).startsWith(ConsoleTransitionService.EVIDENCE_PREFIX);

        // Second HELD revision abandoned by owner
        TestSyncResult held2 = sync.sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(),
                s.projectId(), null, MILESTONE,
                List.of(tc("s::a"), new CaseInput("s::b", "junit", null, null, null, true),
                        new CaseInput("s::c", "junit", null, null, null, true)),
                List.of(), "c3", Scenario.REASON));
        long headVersion2 = plans.head(s.projectId(), milestoneId).orElseThrow().version();
        TransitionResult abandoned = console.decidePlan(TestOwners.OWNER, null, held2.revisionId(), "ABANDONED",
                headVersion2, OWNER_REASON);
        assertThat(abandoned.to()).isEqualTo("ABANDONED");
        assertThat(plans.head(s.projectId(), milestoneId).orElseThrow().headRevId()).isEqualTo(held.revisionId());

        // Request case waivers and approve/reject via console
        TestWaiverResult w1 = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, "s::a", "NOT_RUN",
                        null, null, "waive a for now")))
                .results().getFirst();
        TestWaiverResult w2 = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, "s::c", "FAIL",
                        null, null, "waive c for now")))
                .results().getFirst();

        TransitionResult approvedW1 = console.decideWaiver(TestOwners.OWNER, null, w1.waiverId(), "APPROVED", w1.version(),
                OWNER_REASON);
        assertThat(approvedW1.to()).isEqualTo("APPROVED");
        assertThat(waivers.find(w1.waiverId()).orElseThrow().state()).isEqualTo(TestWaiverState.APPROVED);

        TransitionResult rejectedW2 = console.decideWaiver(TestOwners.OWNER, null, w2.waiverId(), "REJECTED", w2.version(),
                OWNER_REASON);
        assertThat(rejectedW2.to()).isEqualTo("REJECTED");
        assertThat(waivers.find(w2.waiverId()).orElseThrow().state()).isEqualTo(TestWaiverState.REJECTED);
    }

    @Test
    @DisplayName("Keyset unmetPreview and scoped standings distinguish MET, WAIVED, FAIL, NOT_RUN, occasional flaky pass, and UNSTABLE")
    void unmetPreviewAndScopedStandings(Scenario s) {
        String milestoneId = enableWithMilestone(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestStandings standings = s.bean(TestStandings.class);

        sync.sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null, MILESTONE,
                List.of(tc("k::pass"), tc("k::waived"), tc("k::fail"), tc("k::notrun"), tc("k::flaky_ok"),
                        tc("k::unstable")),
                List.of(), "c1", Scenario.REASON));

        // Approve waiver for k::waived
        TestWaiverResult waived = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, "k::waived",
                        "NOT_RUN", null, null, "not applicable")))
                .results().getFirst();
        console.decideWaiver(TestOwners.OWNER, null, waived.waiverId(), "APPROVED", waived.version(), OWNER_REASON);

        // 3 runs: k::unstable passes on retry 3 times (>= UNSTABLE_LIMIT), k::flaky_ok passes on retry only once
        for (int run = 1; run <= 3; run++) {
            List<ResultInput> results = List.of(
                    new ResultInput(null, "k::pass", "PASS", false, 1, 10L, null),
                    new ResultInput(null, "k::fail", "FAIL", false, 1, 10L, "boom"),
                    new ResultInput(null, "k::flaky_ok", "PASS", run == 3, run == 3 ? 2 : 1, 10L, null),
                    new ResultInput(null, "k::unstable", "PASS", true, 2, 10L, null));
            sync.results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), s.projectId(), null,
                    MILESTONE, "run-" + run, "linux", results, Scenario.REASON));
        }

        List<TestStandings.UnmetCase> unmet = standings.unmetPreview(s.projectId(), milestoneId, 10);
        assertThat(unmet).extracting(TestStandings.UnmetCase::key, TestStandings.UnmetCase::standing)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("k::fail", TestStanding.FAIL),
                        org.assertj.core.groups.Tuple.tuple("k::notrun", TestStanding.NOT_RUN),
                        org.assertj.core.groups.Tuple.tuple("k::unstable", TestStanding.UNSTABLE));

        // Scope standings matches full standings for the subset
        String task = s.bean(SaveService.class).save(Scenario.AUTHOR, new SaveCommand(Scenario.uuid(), "task", null, 0L,
                Fields.of(s.taskFields("scoped")), Scenario.REASON, MILESTONE)).id();
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestScope(s.projectId(), "task", task, "add", null, null, "INCLUDE", "PREFIX",
                        "k::", null, Scenario.REASON)));
        List<String> allIds = s.bean(TestPlanRepository.class).casePage(s.projectId(), null, 0L, 20).stream()
                .map(TestPlanRepository.Case::id).toList();
        Map<String, TestStanding> scoped = standings.ofScope(s.projectId(), milestoneId, allIds, null);
        assertThat(scoped).isEqualTo(standings.of(s.projectId(), milestoneId));
    }
}
