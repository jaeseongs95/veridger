// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.tests;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.support.TestBeans;
import org.veridger.application.write.TestGate;
import org.veridger.database.repository.MilestoneRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestCompletionWaiverRepository;
import org.veridger.database.repository.TestItemRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;

/** The coverage of milestones reads how the cases of all its kinds stand at once. */
@VeridgerKind("UNIT")
class RecordChecksTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8936")
    @Test
    @DisplayName("the coverage of several kinds and milestones reads the standings once, for the cases of each milestone")
    void theStandingsAreReadOnce() {
        MilestoneRepository milestones = mock(MilestoneRepository.class);
        TestScopeRepository links = mock(TestScopeRepository.class);
        TestStandings standings = mock(TestStandings.class);
        when(milestones.itemsOf(eq("P"), any(), eq(HistoryEntity.ISSUE))).thenReturn(Map.of("m1", List.of(item("I-1"))));
        when(milestones.itemsOf(eq("P"), any(), eq(HistoryEntity.SPEC)))
                .thenReturn(Map.of("m1", List.of(item("S-1")), "m2", List.of(item("S-1"))));
        when(milestones.itemsOf(eq("P"), any(), eq(HistoryEntity.TASK))).thenReturn(Map.of("m1", List.of(item("T-1"))));
        scope(links, HistoryEntity.ISSUE, "I-1", "A");
        scope(links, HistoryEntity.TASK, "T-1", "B");
        when(links.linksOf("P", "SPEC", List.of("S-1")))
                .thenReturn(Map.of(new TestScopeRepository.Owner("SPEC", "S-1"), List.of(link("SPEC", "S-1", "C"))));
        when(standings.ofScopes(eq("P"), any())).thenReturn(Map.of(
                "m1", new TestStandings.Scoped(Map.of("A", TestStanding.MET, "B", TestStanding.FAIL, "C", TestStanding.MET),
                        Map.of()),
                "m2", new TestStandings.Scoped(Map.of("C", TestStanding.NOT_RUN), Map.of())));
        RecordChecks checks = TestBeans.assemble(RecordChecks.class, List.of(milestones, links, standings,
                mock(TestGate.class), mock(TestItemRepository.class), mock(TestCompletionWaiverRepository.class),
                mock(RecordTexts.class), mock(RecordsOutsideMilestones.class), mock(TestCaseRepository.class),
                mock(RecordItems.class)));

        Map<String, RecordChecks.Coverage> found = checks.milestones("P", List.of("m1", "m2"));

        ArgumentCaptor<Map<String, Collection<String>>> asked = ArgumentCaptor.captor();
        verify(standings).ofScopes(eq("P"), asked.capture());
        assertThat(asked.getValue()).isEqualTo(Map.of("m1", Set.of("A", "B", "C"), "m2", Set.of("C")));
        assertThat(found.get("m1").kinds()).flatExtracting(RecordChecks.OfKind::rows)
                .extracting(RecordChecks.Row::id, RecordChecks.Row::standing)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("I-1", RecordChecks.Standing.CONFIRMED_UNSPLIT),
                        org.assertj.core.groups.Tuple.tuple("S-1", RecordChecks.Standing.CONFIRMED_UNSPLIT),
                        org.assertj.core.groups.Tuple.tuple("T-1", RecordChecks.Standing.FAILED));
        assertThat(found.get("m2").kinds()).flatExtracting(RecordChecks.OfKind::rows)
                .extracting(RecordChecks.Row::id, RecordChecks.Row::standing)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("S-1", RecordChecks.Standing.NOT_RUN));
    }

    private static MilestoneRepository.Item item(String id) {
        return new MilestoneRepository.Item(id, id, "OPEN", null);
    }

    /** A record whose test scope reads the milestone m1 and holds one case. */
    private static void scope(TestScopeRepository links, HistoryEntity kind, String id, String caseId) {
        TestScopeRepository.Owner owner = new TestScopeRepository.Owner(kind.name(), id);
        when(links.linksOf("P", kind.name(), List.of(id))).thenReturn(Map.of(owner, List.of(link(kind.name(), id, caseId))));
        when(links.membersOf(kind.name(), List.of(id))).thenReturn(Map.of(owner, Set.of(caseId)));
    }

    private static TestScopeRepository.Link link(String entity, String id, String caseId) {
        return new TestScopeRepository.Link("P", entity, id, 1, "m1", TestSelectorMode.INCLUDE, TestPatternKind.CASE, caseId,
                null, null, null, null, "author", Instant.EPOCH);
    }
}
