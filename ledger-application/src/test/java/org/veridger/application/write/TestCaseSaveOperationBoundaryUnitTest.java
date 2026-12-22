// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.admin.ProjectAttributeService;
import org.veridger.application.gate.GateSession;
import org.veridger.application.gate.WriteGate;
import org.veridger.application.history.HistoryWriter;
import org.veridger.application.receipt.ReceiptService;
import org.veridger.application.tests.TestStandings;
import org.veridger.database.repository.CommonCodeRepository;
import org.veridger.database.repository.IdAllocator;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestMilestonePin;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.database.repository.TestWaiverRepository;
import org.veridger.domain.error.ConflictCode;
import org.veridger.domain.error.ConflictException;
import org.veridger.domain.error.TransitionCode;
import org.veridger.domain.error.TransitionException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.Project;
import org.veridger.domain.model.ProjectAttributes;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.MilestoneStatus;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OperationKey;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Reason;
import org.veridger.domain.value.TestCaseKey;

class TestCaseSaveOperationBoundaryUnitTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(T0, ZoneOffset.UTC);

    private static WriteContext authorCtx() {
        return new WriteContext(new GateSession(AuthorId.of("claude:a"), Channel.AUTHOR),
                Reason.of("save test case boundary reason"), OperationKey.parse(UUID.randomUUID().toString()));
    }

    @Test
    @DisplayName("TestCaseSaveOperation enforces edit/create option guards, optimistic version conflict, and anti-gaming milestone boundaries")
    void enforcesGuardsVersionConflictAndAntiGamingMilestoneBoundaries() {
        WriteGate gate = mock(WriteGate.class);
        ReceiptService receipts = mock(ReceiptService.class);
        Rows rows = mock(Rows.class);
        IdAllocator ids = mock(IdAllocator.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        ProjectAttributeService attributes = mock(ProjectAttributeService.class);
        MilestoneRepository milestoneRepo = mock(MilestoneRepository.class);
        TestMilestones milestones = new TestMilestones(attributes, milestoneRepo);
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestRunRepository runs = mock(TestRunRepository.class);
        TestWaiverRepository waivers = mock(TestWaiverRepository.class);
        TestMilestonePin milestonePin = mock(TestMilestonePin.class);
        TestScopes scopes = mock(TestScopes.class);
        TestStandings standings = mock(TestStandings.class);
        HistoryWriter history = mock(HistoryWriter.class);

        TestCaseSaveOperation op = new TestCaseSaveOperation(gate, receipts, rows, ids, codes, attributes, milestones,
                milestoneRepo, cases, runs, waivers, milestonePin, scopes, standings, history, CLOCK);

        Project proj = mock(Project.class);
        when(proj.id()).thenReturn(ProjectId.of("p1"));
        when(proj.code()).thenReturn(ProjectCode.of("DEMO"));
        when(rows.project(ProjectId.of("p1"))).thenReturn(proj);
        ProjectAttributes attrs = mock(ProjectAttributes.class);
        when(attrs.testGate()).thenReturn(true);
        when(attrs.testsEnabled()).thenReturn(true);
        when(attributes.of("p1")).thenReturn(attrs);

        // 1. Edit with non-empty milestoneIds or milestones -> EXISTS_ONLY_FOR
        TestCaseSaveCommand editWithMsIds = new TestCaseSaveCommand("op-1", "p1", "DEMO-TC-UNIT-0001", 0L, null,
                "T", "P", null, null, null, null, null, null, null, null, null, List.of("ms1"), List.of(), "r");
        assertThatThrownBy(() -> op.prepare(editWithMsIds))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("milestone_ids");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
                });

        TestCaseSaveCommand editWithMsNames = new TestCaseSaveCommand("op-2", "p1", "DEMO-TC-UNIT-0001", 0L, null,
                "T", "P", null, null, null, null, null, null, null, null, null, List.of(), List.of("1.0"), "r");
        assertThatThrownBy(() -> op.prepare(editWithMsNames))
                .isInstanceOfSatisfying(ValidationException.class, e -> {
                    assertThat(e.issues().getFirst().path()).isEqualTo("milestones");
                    assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR);
                });

        // 2. Create with non-blank state -> EXISTS_ONLY_FOR
        TestCaseSaveCommand createWithState = new TestCaseSaveCommand("op-3", "p1", null, null, "UNIT",
                "T", "P", null, null, null, null, null, null, null, null, "RETIRED", null, null, "r");
        assertThatThrownBy(() -> op.prepare(createWithState).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ValidationException.class, e ->
                        assertThat(e.issues().getFirst().reason()).isEqualTo(ValidationReason.EXISTS_ONLY_FOR));

        // 3. Edit retiring against disabled link (skipped), missing milestone (skipped), and active link -> VERSION_CONFLICT when updateCase=false
        TestCaseKey k1 = TestCaseKey.of("pkg.A.t1", "test_ref");
        TestCaseRepository.Case existing = new TestCaseRepository.Case("DEMO-TC-UNIT-0001", "p1", "UNIT", 1, 1,
                "T1", "P1", null, null, null, null, "pkg.A.t1", k1.hash(), k1.hash(), "junit5", "A.java", null, null,
                TestCaseState.ACTIVE, 1L, "user:a", T0, "user:a", T0);
        when(cases.findCase("p1", "DEMO-TC-UNIT-0001")).thenReturn(Optional.of(existing));

        TestCaseRepository.CaseMilestone disabledLink = new TestCaseRepository.CaseMilestone("ms-dis", true, 1L, "u", T0);
        TestCaseRepository.CaseMilestone missingMsLink = new TestCaseRepository.CaseMilestone("ms-gone", false, 1L, "u", T0);
        TestCaseRepository.CaseMilestone activeLink = new TestCaseRepository.CaseMilestone("ms-act", false, 1L, "u", T0);
        when(cases.caseMilestones("p1", "DEMO-TC-UNIT-0001")).thenReturn(List.of(disabledLink, missingMsLink, activeLink));
        when(milestoneRepo.findById("p1", "ms-dis")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("ms-dis", "0.9", null, MilestoneStatus.ARCHIVED, 0)));
        when(milestoneRepo.findById("p1", "ms-gone")).thenReturn(Optional.empty());
        when(milestoneRepo.findById("p1", "ms-act")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("ms-act", "1.0", null, MilestoneStatus.ACTIVE, 1)));
        when(runs.ensureSummary(eq("p1"), any()))
                .thenReturn(new TestRunRepository.Summary("p1", "ms-act", 1, 1, 0, 0, 0, 1L, 0L));
        when(standings.ofScope("p1", "ms-act", List.of("DEMO-TC-UNIT-0001"), null))
                .thenReturn(Map.of("DEMO-TC-UNIT-0001", TestStanding.MET));
        when(scopes.checkSingleCaseReduction(eq("p1"), eq("ms-act"), any(), eq(false), eq(TestStanding.MET), eq(false)))
                .thenReturn(new TestScopes.ScopeReduction(0, 1, 0, List.of()));
        when(cases.updateCase(any(), eq(1L))).thenReturn(false);

        TestCaseSaveCommand retireConflict = new TestCaseSaveCommand("op-4", "p1", "DEMO-TC-UNIT-0001", 1L, null,
                null, null, null, null, null, null, null, null, null, null, "RETIRED", null, null, "r");
        assertThatThrownBy(() -> op.prepare(retireConflict).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(ConflictException.class, e ->
                        assertThat(e.code()).isEqualTo(ConflictCode.VERSION_CONFLICT));

        // 4. Edit retiring when enabled link belongs to an ARCHIVED milestone -> MILESTONE_NOT_ACTIVE
        TestCaseRepository.CaseMilestone archivedLink = new TestCaseRepository.CaseMilestone("ms-arch", false, 1L, "u", T0);
        when(cases.caseMilestones("p1", "DEMO-TC-UNIT-0001")).thenReturn(List.of(archivedLink));
        when(milestoneRepo.findById("p1", "ms-arch")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("ms-arch", "0.5", null, MilestoneStatus.ARCHIVED, 0)));
        assertThatThrownBy(() -> op.prepare(retireConflict).execute().apply(authorCtx()))
                .isInstanceOfSatisfying(TransitionException.class, e ->
                        assertThat(e.code()).isEqualTo(TransitionCode.MILESTONE_NOT_ACTIVE));
    }
}
