// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.admin.MilestoneService.Change;
import org.veridger.application.admin.MilestoneService.Outcome;
import org.veridger.application.gate.ProjectPinner;
import org.veridger.application.support.TestBeans;
import org.veridger.application.tests.MilestoneVerdicts;
import org.veridger.application.write.ConsoleMilestoneHistory;
import org.veridger.application.write.ReopenedMilestones;
import org.veridger.application.write.SaveService;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestRunRepository;
import org.veridger.domain.rule.MilestoneStatus;

/**
 * A milestone gets its test summary row in the same call that creates it, on the console and on the author batch alike: the
 * gate and the readiness read that row and never build it on a read.
 */
@VeridgerKind("UNIT")
class MilestoneSummaryRowTest {

    private MilestoneRepository milestones;
    private TestRunRepository testRuns;
    private MilestoneService service;

    @BeforeEach
    void setUp() {
        milestones = mock(MilestoneRepository.class);
        testRuns = mock(TestRunRepository.class);
        service = TestBeans.assemble(MilestoneService.class, List.of(mock(ProjectPinner.class), milestones,
                mock(EntityLookupRepository.class), mock(SaveService.class), mock(OwnerAuditWriter.class),
                mock(ConsoleMilestoneHistory.class), testRuns, mock(ReopenedMilestones.class), mock(MilestoneVerdicts.class),
                mock(org.veridger.application.tests.MilestoneItemTests.class)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7605")
    @Test
    @DisplayName("adding a milestone on the console creates its test summary row under the new id")
    void consoleAddCreatesTheSummaryRow() {
        when(milestones.insert(eq("p1"), anyString(), eq("1.0.0"), eq("first"))).thenReturn(3L);

        service.add("p1", "1.0.0", "first");

        ArgumentCaptor<String> id = ArgumentCaptor.forClass(String.class);
        verify(milestones).insert(eq("p1"), id.capture(), eq("1.0.0"), eq("first"));
        verify(testRuns).ensureSummary("p1", id.getValue());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7606")
    @Test
    @DisplayName("creating a milestone through the author batch creates its test summary row under the id it answers")
    void batchCreateCreatesTheSummaryRow() {
        when(milestones.insert(eq("p1"), anyString(), eq("2.0.0"), eq(null))).thenReturn(1L);

        Outcome outcome = service.applyAuthorizedChange(
                new Change("p1", null, "2.0.0", true, null, null, Set.of(), Set.of(), null));

        assertThat(outcome.created()).isTrue();
        verify(milestones).insert("p1", outcome.id(), "2.0.0", null);
        verify(testRuns).ensureSummary("p1", outcome.id());
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7607")
    @Test
    @DisplayName("editing a milestone that exists creates no summary row")
    void batchEditCreatesNoSummaryRow() {
        when(milestones.find("p1", "3.0.0")).thenReturn(Optional.of(
                new MilestoneRepository.Stored("mid-3", "3.0.0", null, MilestoneStatus.ACTIVE, 1L, 0L)));

        service.applyAuthorizedChange(new Change("p1", null, "3.0.0", false, "now described", null, Set.of(), Set.of(), 0L));

        verify(milestones, never()).insert(any(), any(), any(), any());
        verify(testRuns, never()).ensureSummary(any(), any());
    }
}
