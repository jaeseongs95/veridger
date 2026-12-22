// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Objects;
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
import org.veridger.application.write.ConsoleTestCaseOperation.BulkLinkResult;
import org.veridger.application.write.ConsoleTestCaseOperation.CreateCaseCommand;
import org.veridger.application.write.ConsoleTestCaseOperation.EditCaseCommand;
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
import org.veridger.application.write.WriteResult.TestCaseSaveResult;
import org.veridger.application.write.WriteResult.TestWaiverResult;
import org.veridger.application.write.WriteResult.TransitionResult;
import org.veridger.database.repository.HistoryRepository;
import org.veridger.database.repository.TestCaseRepository;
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
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestWaiverState;
import org.veridger.testing.TestOwners;

/**
 * Console mutations and scoped standings for the v17 "Tests & Verifications" console: test case creation/editing,
 * individual & bulk milestone linking/carry-over, owner Anti-Gaming overrides and case waiver decisions (while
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
        return new CaseInput("UNIT", key, key, "Verify " + key, null, null, null, null, "junit", null, null, null);
    }

    @Test
    @DisplayName("Console case creation, editing, multi-milestone linking, bulk link, and carry-over validate inputs and enforce project/milestone guards")
    void consoleCaseCreationEditingAndBulkLink(Scenario s) {
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        HistoryRepository history = s.bean(HistoryRepository.class);

        // Disabled project is refused
        Expect.fails(() -> console.createCase(TestOwners.OWNER,
                new CreateCaseCommand(s.projectId(), "MANUAL", "Disabled Case", "Verify disabled guard", null, null,
                        null, null, null, null, null, null, List.of(), Scenario.uuid())),
                TransitionCode.TESTS_DISABLED);

        String milestoneId = enableWithMilestone(s);
        s.ensureMilestone("15.2.0");
        String secondMilestoneId = s.bean(MilestoneService.class).list(s.projectId(), true).stream()
                .filter(m -> "15.2.0".equals(m.name())).findFirst().orElseThrow().id();

        // Catalog-only automated case normalizes/sorts tags and assigns <CODE>-TC-UNIT-0001
        TestCaseSaveResult catalogOnly = console.createCase(TestOwners.OWNER,
                new CreateCaseCommand(s.projectId(), "UNIT", "Catalog Case", "Verify catalog registration",
                        "Precondition A", "1. Step one", "Expected result", "P1", "  manual::catalog_case  ",
                        "junit", "src/test/ManualTest.java", "regression, smoke, smoke", List.of(), Scenario.uuid()));
        assertThat(catalogOnly.id()).isEqualTo(s.code() + "-TC-UNIT-0001");
        assertThat(catalogOnly.milestoneIds()).isEmpty();
        TestCaseRepository.Case stored = caseRepo.findCase(catalogOnly.id()).orElseThrow();
        assertThat(stored.testRef()).isEqualTo("manual::catalog_case");
        assertThat(stored.tags()).isEqualTo("regression,smoke");
        assertThat(history.findByEntityAndEntityIdOrderById(HistoryEntity.TEST_CASE, catalogOnly.id())).hasSize(1);

        // Duplicate testRef refused
        Expect.fails(() -> console.createCase(TestOwners.OWNER,
                new CreateCaseCommand(s.projectId(), "UNIT", "Dup Case", "Verify duplicate refusal", null, null, null,
                        null, "manual::catalog_case", "junit", null, null, List.of(), Scenario.uuid())),
                ConflictCode.DUPLICATE_KEY);

        // testRef naming a ledger id is refused
        var ledgerIdErr = Expect.failure(() -> console.createCase(TestOwners.OWNER,
                new CreateCaseCommand(s.projectId(), "UNIT", "Bad Ref", "Verify ledger id rejection", null, null, null,
                        null, "manual::" + s.code() + "-I-0001", null, null, null, List.of(), Scenario.uuid())),
                ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(ledgerIdErr).reason()).isEqualTo(ValidationReason.TEST_KEY_LEDGER_ID);

        // Registration with active milestone links case and refreshes summary
        TestCaseSaveResult planned = console.createCase(TestOwners.OWNER,
                new CreateCaseCommand(s.projectId(), "MANUAL", "Planned Manual Case", "Verify manual QA flow",
                        "Logged in", "1. Click button", "Banner shown", "P1", null, null, null, null,
                        List.of(milestoneId), Scenario.uuid()));
        assertThat(planned.id()).isEqualTo(s.code() + "-TC-MANUAL-0001");
        assertThat(planned.milestoneIds()).containsExactly(milestoneId);
        assertThat(caseRepo.findCase(planned.id()).orElseThrow().testRef()).isNull();
        assertThat(caseRepo.milestoneLinks(s.projectId(), milestoneId)).containsOnlyKeys(planned.id());
        assertThat(s.bean(TestRunRepository.class).summary(s.projectId(), milestoneId).orElseThrow().notRun())
                .isEqualTo(1);

        // Edit case with optimistic locking
        Expect.fails(() -> console.editCase(TestOwners.OWNER,
                new EditCaseCommand(s.projectId(), planned.id(), planned.version() + 9, "Updated Title",
                        "Updated purpose", null, null, null, "P1", null, null, null, null, "ACTIVE", OWNER_REASON,
                        Scenario.uuid())),
                ConflictCode.VERSION_CONFLICT);
        TestCaseSaveResult edited = console.editCase(TestOwners.OWNER,
                new EditCaseCommand(s.projectId(), planned.id(), planned.version(), "Updated Title",
                        "Updated purpose", null, "1. Revised step", "Banner hidden", "P2", null, null, null,
                        "qa", "ACTIVE", OWNER_REASON, Scenario.uuid()));
        assertThat(edited.version()).isEqualTo(planned.version() + 1);
        assertThat(caseRepo.findCase(planned.id()).orElseThrow().title()).isEqualTo("Updated Title");

        // Second addition to the same milestone preserves prior members
        TestCaseSaveResult second = console.createCase(TestOwners.OWNER,
                new CreateCaseCommand(s.projectId(), "UNIT", "Planned Case 2", "Verify second case", null, null, null,
                        null, "manual::planned_case_2", "pytest", null, null, List.of(milestoneId), Scenario.uuid()));
        assertThat(caseRepo.milestoneLinks(s.projectId(), milestoneId)).containsOnlyKeys(planned.id(), second.id());

        // Bulk link active cases to milestoneId links the catalog-only case and skips already-linked 2 cases
        // Advance publish_seq on both milestones first so linkedSeq propagation is verified with non-zero sequences
        TestSyncService sync = s.bean(TestSyncService.class);
        TestRunRepository runRepo = s.bean(TestRunRepository.class);
        sync.results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), milestoneId, null,
                "bulk-seq-ms1", "linux", List.of(new ResultInput(null, "manual::planned_case_2", "PASS", false, 1, 5L,
                        null)), Scenario.REASON));
        long ms1Seq = runRepo.summary(s.projectId(), milestoneId).orElseThrow().publishSeq();
        assertThat(ms1Seq).isPositive();
        String bulkKey = Scenario.uuid();
        BulkLinkResult bulk = console.bulkLinkActiveCases(TestOwners.OWNER, s.projectId(), milestoneId, bulkKey);
        assertThat(bulk.linkedCount()).isEqualTo(1);
        assertThat(bulk.skippedCount()).isEqualTo(2);
        assertThat(caseRepo.findMilestoneLink(s.projectId(), catalogOnly.id(), milestoneId).orElseThrow().linkedSeq())
                .isEqualTo(ms1Seq);
        assertThat(Objects.requireNonNull(history.findByEntityAndEntityIdOrderById(HistoryEntity.TEST_CASE,
                catalogOnly.id()).getLast().operationKey()).value()).isEqualTo(bulkKey);

        // Carry over active enabled cases from milestoneId to secondMilestoneId
        TestCaseSaveResult secondSeed = console.createCase(TestOwners.OWNER,
                new CreateCaseCommand(s.projectId(), "UNIT", "Second Seed Case", "Advance publish seq on target",
                        null, null, null, null, "manual::second_seed", "junit", null, null,
                        List.of(secondMilestoneId), Scenario.uuid()));
        sync.results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), secondMilestoneId, null,
                "bulk-seq-ms2", "linux", List.of(new ResultInput(null, "manual::second_seed", "PASS", false, 1, 5L,
                        null)), Scenario.REASON));
        console.changeCaseMilestone(TestOwners.OWNER, secondSeed.id(), secondMilestoneId, true, Scenario.uuid());
        long ms2Seq = runRepo.summary(s.projectId(), secondMilestoneId).orElseThrow().publishSeq();
        assertThat(ms2Seq).isPositive();
        String carryKey = Scenario.uuid();
        BulkLinkResult carried = console.carryOverCases(TestOwners.OWNER, s.projectId(), milestoneId, secondMilestoneId,
                carryKey);
        assertThat(carried.linkedCount()).isEqualTo(3);
        assertThat(carried.skippedCount()).isZero();
        assertThat(caseRepo.milestoneLinks(s.projectId(), secondMilestoneId))
                .containsOnlyKeys(catalogOnly.id(), planned.id(), second.id());
        for (String carriedId : List.of(catalogOnly.id(), planned.id(), second.id())) {
            assertThat(caseRepo.findMilestoneLink(s.projectId(), carriedId, secondMilestoneId).orElseThrow().linkedSeq())
                    .isEqualTo(ms2Seq);
        }
        assertThat(Objects.requireNonNull(history.findByEntityAndEntityIdOrderById(HistoryEntity.TEST_CASE,
                catalogOnly.id()).getLast().operationKey()).value()).isEqualTo(carryKey);

        // Closed milestone refuses new linked case creation
        s.bean(MilestoneService.class).changeStatus(s.projectId(), milestoneId, MilestoneStatus.CLOSED, true,
                TestOwners.OWNER);
        Expect.fails(() -> console.createCase(TestOwners.OWNER,
                new CreateCaseCommand(s.projectId(), "MANUAL", "Closed Case", "Verify closed milestone guard", null,
                        null, null, null, null, null, null, null, List.of(milestoneId), Scenario.uuid())),
                TransitionCode.MILESTONE_NOT_ACTIVE);
    }

    @Test
    @DisplayName("Console owner overrides Anti-Gaming unlinks/retires and decides case waivers while MCP agent rules stay enforced")
    void consoleOwnerOverridesAndWaiverDecisions(Scenario s) {
        String milestoneId = enableWithMilestone(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        TestWaiverRepository waivers = s.bean(TestWaiverRepository.class);
        HistoryRepository history = s.bean(HistoryRepository.class);

        sync.sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null, MILESTONE,
                null, null, null, List.of(tc("s::a"), tc("s::b"), tc("s::c")), List.of(), "c1", Scenario.REASON));

        // Author attempting to disable unmet s::b is hard-refused by v17 Anti-Gaming
        var antiGaming = Expect.failure(() -> sync.sync(Scenario.AUTHOR, new TestSyncCommand(
                UUID.randomUUID().toString(), s.projectId(), null, MILESTONE, null, null, null,
                List.of(tc("s::a"),
                        new CaseInput("UNIT", "s::b", "s::b", "Verify s::b", null, null, null, null, "junit", null,
                                null, true),
                        tc("s::c")),
                List.of(), "c2", Scenario.REASON)), ValidationCode.VALIDATION_FAILED);
        assertThat(Expect.firstIssue(antiGaming).reason()).isEqualTo(ValidationReason.TEST_CASE_UNMET_PROTECTED);

        // Owner at the admin console can unlink unmet s::b cleanly:
        // verifies test_case_state deletion, standing waiver expiration, scope membership removal, summary refresh,
        // and stale-result NOT_RUN guard + scope membership restoration on console relink.
        String caseB = caseRepo.casePage(s.projectId(), milestoneId, null, null, null, null, "s::b", 0L, 10)
                .getFirst().id();
        var taskRes = s.bean(org.veridger.application.write.SaveService.class).save(Scenario.AUTHOR,
                new org.veridger.application.write.SaveCommand(Scenario.uuid(), "task", null, 0L,
                        org.veridger.application.support.Fields.of(s.taskFields("console-scope-task")),
                        Scenario.REASON, MILESTONE));
        s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(), List.of(
                new BatchOpInput.TestScope(s.projectId(), "task", taskRes.id(), "add", milestoneId, null,
                        "INCLUDE", "PREFIX", "s::", null, Scenario.REASON)));
        sync.results(Scenario.AUTHOR, new TestResultsCommand(UUID.randomUUID().toString(), s.projectId(), milestoneId,
                null, null, "linux", List.of(new ResultInput(null, "s::b", "FAIL", false, 1, 5L, null)),
                Scenario.REASON));
        TestWaiverResult waiverB = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", milestoneId, null, caseB, null, "FAIL",
                        null, null, "waive b before console unlink")))
                .results().getFirst();
        var runRepo = s.bean(TestRunRepository.class);
        var scopeRepo = s.bean(org.veridger.database.repository.TestScopeRepository.class);
        var scopeOwner = new org.veridger.database.repository.TestScopeRepository.Owner("TASK", taskRes.id());
        assertThat(scopeRepo.members(scopeOwner)).contains(caseB);
        assertThat(runRepo.countedStates(s.projectId(), milestoneId)).containsKey(caseB);

        console.changeCaseMilestone(TestOwners.OWNER, caseB, milestoneId, true, Scenario.uuid());
        assertThat(caseRepo.findMilestoneLink(s.projectId(), caseB, milestoneId)).isEmpty();
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_case_state WHERE project_id = ? AND milestone_id = ? AND case_id = ?")
                .params(s.projectId(), milestoneId, caseB).query(Long.class).single()).isZero();
        assertThat(waivers.find(waiverB.waiverId()).orElseThrow().state())
                .isEqualTo(org.veridger.domain.rule.TestWaiverState.EXPIRED);
        assertThat(scopeRepo.members(scopeOwner)).doesNotContain(caseB);
        assertThat(runRepo.summary(s.projectId(), milestoneId).orElseThrow().members()).isEqualTo(2);
        HistoryEntry unlinkHistory = history.findByEntityAndEntityIdOrderById(HistoryEntity.TEST_CASE, caseB).getLast();
        assertThat(unlinkHistory.evidenceUri()).startsWith(ConsoleTransitionService.EVIDENCE_PREFIX);

        // Relinking caseB via console restores scope membership while keeping standing NOT_RUN until re-run
        console.changeCaseMilestone(TestOwners.OWNER, caseB, milestoneId, false, Scenario.uuid());
        assertThat(scopeRepo.members(scopeOwner)).contains(caseB);
        assertThat(s.bean(TestStandings.class).of(s.projectId(), milestoneId).get(caseB)).isEqualTo(TestStanding.NOT_RUN);
        assertThat(runRepo.summary(s.projectId(), milestoneId).orElseThrow().members()).isEqualTo(3);
        // Unlink again so subsequent waiver assertions below match original state (s::a, s::c)
        console.changeCaseMilestone(TestOwners.OWNER, caseB, milestoneId, true, Scenario.uuid());

        // Request case waivers for s::a and s::c
        TestWaiverResult w1 = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, "s::a", "NOT_RUN",
                        null, null, "waive a for now")))
                .results().getFirst();
        TestWaiverResult w2 = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, "s::c", "FAIL",
                        null, null, "waive c for now")))
                .results().getFirst();

        // Agent same-session waiver approval is still refused over MCP
        s.grant(Scenario.AUTHOR, s.projectId(), "issue", "spec", "task", "deliverable", "verify",
                "test_sync", "test_upload", "test_scope", "test_review");
        Expect.fails(() -> s.bean(ReviewService.class).review(Scenario.AUTHOR,
                new TransitionCommand(UUID.randomUUID().toString(), "test_waiver", w1.waiverId(), w1.version(),
                        "APPROVED", Scenario.REASON, null, null, null)),
                TransitionCode.SAME_SESSION);

        // Stale version rejected on console too
        Expect.fails(() -> console.decideWaiver(TestOwners.OWNER, Scenario.uuid(), w1.waiverId(), "APPROVED",
                w1.version() + 99, OWNER_REASON), ConflictCode.VERSION_CONFLICT);

        // Owner approves w1 and rejects w2 at the admin console
        TransitionResult approvedW1 = console.decideWaiver(TestOwners.OWNER, Scenario.uuid(), w1.waiverId(), "APPROVED",
                w1.version(), OWNER_REASON);
        assertThat(approvedW1.to()).isEqualTo("APPROVED");
        assertThat(approvedW1.login()).isEqualTo("ledger_reviewer");
        assertThat(waivers.find(w1.waiverId()).orElseThrow().state()).isEqualTo(TestWaiverState.APPROVED);
        HistoryEntry waiverHistory = history.findByEntityAndEntityIdOrderById(HistoryEntity.TEST_CASE, w1.caseId())
                .getLast();
        assertThat(waiverHistory.evidenceUri()).startsWith(ConsoleTransitionService.EVIDENCE_PREFIX);

        TransitionResult rejectedW2 = console.decideWaiver(TestOwners.OWNER, Scenario.uuid(), w2.waiverId(), "REJECTED",
                w2.version(), OWNER_REASON);
        assertThat(rejectedW2.to()).isEqualTo("REJECTED");
        assertThat(waivers.find(w2.waiverId()).orElseThrow().state()).isEqualTo(TestWaiverState.REJECTED);

        // Retiring the first case at the console expires its approved waiver
        TestCaseRepository.Case caseA = caseRepo.findCase(s.projectId(), w1.caseId()).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), caseA.id(), caseA.version(),
                caseA.title(), caseA.purpose(), null, null, null, null, caseA.testRef(), caseA.framework(),
                caseA.sourcePath(), caseA.tags(), TestCaseState.RETIRED.name(), OWNER_REASON, Scenario.uuid()));
        assertThat(waivers.find(w1.waiverId()).orElseThrow().state()).isEqualTo(TestWaiverState.EXPIRED);
    }

    @Test
    @DisplayName("Console reactivation and combined reactivation with test_ref change reset linked_seq, clear state, and expire standing waivers")
    void consoleReactivationCombinedRefChangeAndWaiverExpiry(Scenario s) {
        String milestoneId = enableWithMilestone(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestCaseRepository caseRepo = s.bean(TestCaseRepository.class);
        TestRunRepository runRepo = s.bean(TestRunRepository.class);
        TestWaiverRepository waivers = s.bean(TestWaiverRepository.class);
        TestStandings standings = s.bean(TestStandings.class);

        sync.sync(Scenario.AUTHOR, new TestSyncCommand(Scenario.uuid(), s.projectId(), null, MILESTONE,
                null, null, null, List.of(tc("r::a")), List.of(), "c1", Scenario.REASON));
        sync.results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), milestoneId,
                null, "run-r1", "linux", List.of(new ResultInput(null, "r::a", "PASS", false, 1, 5L, null)),
                Scenario.REASON));
        long seq1 = runRepo.summary(s.projectId(), milestoneId).orElseThrow().publishSeq();
        assertThat(seq1).isPositive();
        String caseId = caseRepo.casePage(s.projectId(), milestoneId, null, null, null, null, "r::a", 0L, 10)
                .getFirst().id();
        assertThat(standings.of(s.projectId(), milestoneId).get(caseId)).isEqualTo(TestStanding.MET);

        // (a) Console RETIRED -> ACTIVE resets linked_seq to current publishSeq and drops stale PASS
        TestCaseRepository.Case c = caseRepo.findCase(s.projectId(), caseId).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), c.id(), c.version(), c.title(),
                c.purpose(), null, null, null, null, c.testRef(), c.framework(), c.sourcePath(), c.tags(),
                TestCaseState.RETIRED.name(), OWNER_REASON, Scenario.uuid()));
        c = caseRepo.findCase(s.projectId(), caseId).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), c.id(), c.version(), c.title(),
                c.purpose(), null, null, null, null, c.testRef(), c.framework(), c.sourcePath(), c.tags(),
                TestCaseState.ACTIVE.name(), OWNER_REASON, Scenario.uuid()));
        assertThat(caseRepo.findCase(s.projectId(), caseId).orElseThrow().state()).isEqualTo(TestCaseState.ACTIVE);
        assertThat(caseRepo.findMilestoneLink(s.projectId(), caseId, milestoneId).orElseThrow().linkedSeq())
                .isEqualTo(seq1);
        assertThat(standings.of(s.projectId(), milestoneId).get(caseId)).isEqualTo(TestStanding.NOT_RUN);

        // (b) & (c) Combined reactivation + test_ref change resets linked_seq, deletes test_case_state, and expires a standing waiver on reactivation
        sync.results(Scenario.AUTHOR, new TestResultsCommand(Scenario.uuid(), s.projectId(), milestoneId,
                null, "run-r2", "linux", List.of(new ResultInput(null, "r::a", "PASS", false, 1, 5L, null)),
                Scenario.REASON));
        long seq2 = runRepo.summary(s.projectId(), milestoneId).orElseThrow().publishSeq();
        assertThat(seq2).isGreaterThan(seq1);
        c = caseRepo.findCase(s.projectId(), caseId).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), c.id(), c.version(), c.title(),
                c.purpose(), null, null, null, null, c.testRef(), c.framework(), c.sourcePath(), c.tags(),
                TestCaseState.RETIRED.name(), OWNER_REASON, Scenario.uuid()));
        String legacyWaiverId = Scenario.uuid();
        java.sql.Timestamp nowTs = java.sql.Timestamp.from(s.ctx().clock().instant());
        s.ctx().jdbc().sql("INSERT INTO test_case_waiver (id, project_id, milestone_id, case_id, waiver_kind, reason, "
                + "state, requested_by, requested_at, decided_by, decided_at, decide_reason, version) "
                + "VALUES (?, ?, ?, ?, 'FAIL', 'pre-existing waiver', 'APPROVED', ?, ?, ?, ?, 'approved', 1)")
                .params(legacyWaiverId, s.projectId(), milestoneId, caseId, Scenario.AUTHOR, nowTs,
                        TestOwners.OWNER.value(), nowTs)
                .update();
        c = caseRepo.findCase(s.projectId(), caseId).orElseThrow();
        console.editCase(TestOwners.OWNER, new EditCaseCommand(s.projectId(), c.id(), c.version(), c.title(),
                c.purpose(), null, null, null, null, "r::a_new", c.framework(), c.sourcePath(), c.tags(),
                TestCaseState.ACTIVE.name(), OWNER_REASON, Scenario.uuid()));
        TestCaseRepository.Case after = caseRepo.findCase(s.projectId(), caseId).orElseThrow();
        assertThat(after.state()).isEqualTo(TestCaseState.ACTIVE);
        assertThat(after.testRef()).isEqualTo("r::a_new");
        assertThat(caseRepo.findMilestoneLink(s.projectId(), caseId, milestoneId).orElseThrow().linkedSeq())
                .isEqualTo(seq2);
        assertThat(s.ctx().jdbc().sql("SELECT COUNT(*) FROM test_case_state WHERE project_id = ? AND milestone_id = ? "
                + "AND case_id = ?").params(s.projectId(), milestoneId, caseId).query(Long.class).single()).isZero();
        assertThat(standings.of(s.projectId(), milestoneId).get(caseId)).isEqualTo(TestStanding.NOT_RUN);
        assertThat(waivers.find(legacyWaiverId).orElseThrow()).satisfies(w -> {
            assertThat(w.state()).isEqualTo(TestWaiverState.EXPIRED);
            assertThat(w.decideReason()).isEqualTo("test case reactivated");
        });
    }

    @Test
    @DisplayName("Keyset unmetPreview and scoped standings distinguish MET, WAIVED, FAIL, NOT_RUN, occasional flaky pass, and UNSTABLE")
    void unmetPreviewAndScopedStandings(Scenario s) {
        String milestoneId = enableWithMilestone(s);
        TestSyncService sync = s.bean(TestSyncService.class);
        ConsoleTestService console = s.bean(ConsoleTestService.class);
        TestStandings standings = s.bean(TestStandings.class);

        sync.sync(Scenario.AUTHOR, new TestSyncCommand(UUID.randomUUID().toString(), s.projectId(), null, MILESTONE,
                null, null, null,
                List.of(tc("k::pass"), tc("k::waived"), tc("k::fail"), tc("k::notrun"), tc("k::flaky_ok"),
                        tc("k::unstable")),
                List.of(), "c1", Scenario.REASON));

        // Approve waiver for k::waived
        TestWaiverResult waived = (TestWaiverResult) s.bean(BatchService.class).batch(Scenario.AUTHOR, Scenario.uuid(),
                List.of(new BatchOpInput.TestWaiver(s.projectId(), "request", null, MILESTONE, null, "k::waived",
                        "NOT_RUN", null, null, "not applicable")))
                .results().getFirst();
        console.decideWaiver(TestOwners.OWNER, Scenario.uuid(), waived.waiverId(), "APPROVED", waived.version(),
                OWNER_REASON);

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
        assertThat(unmet).extracting(TestStandings.UnmetCase::testRef, TestStandings.UnmetCase::standing)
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
        List<String> allIds = s.bean(TestCaseRepository.class)
                .casePage(s.projectId(), null, null, null, null, null, null, 0L, 20).stream()
                .map(TestCaseRepository.Case::id).toList();
        Map<String, TestStanding> scoped = standings.ofScope(s.projectId(), milestoneId, allIds, null);
        assertThat(scoped).isEqualTo(standings.of(s.projectId(), milestoneId));
    }
}
