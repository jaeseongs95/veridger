// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.tests.TestStandings;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTagState;

@VeridgerKind("UNIT")
class TestScopesUnitTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5840")
    @Test
    @DisplayName("TestScopes handles empty selectors, retired cases, incremental updates, closed owners, and returnedAt stand-ins")
    void testScopesBoundaryPaths() {
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestTagRepository tags = mock(TestTagRepository.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        TestStandings standings = mock(TestStandings.class);
        TestGate testGate = mock(TestGate.class);
        TestScopes service = new TestScopes(cases, tags, scopes, lookup, testGate, standings);

        TestCaseRepository.Case active = TestCases.active("P-TC-UNIT-0001", "p1");
        Set<String> none = Set.of();
        TestCaseRepository.Case retired = TestCases.of("P-TC-UNIT-0002", "p1", TestCaseState.RETIRED);
        TestSelector sel = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT");
        assertThat(TestScopes.matchesSingle(List.of(), active, none)).isFalse();
        assertThat(TestScopes.matchesSingle(List.of(sel), retired, none)).isFalse();
        assertThat(TestScopes.matchesSingle(List.of(sel), active, none)).isTrue();

        // updateCaseInMilestone removes when disabled or retired, adds when active & enabled
        TestScopeRepository.Owner openTask = new TestScopeRepository.Owner("TASK", "P-T-0001");
        TestScopeRepository.Owner closedIssue = new TestScopeRepository.Owner("ISSUE", "P-I-0001");
        TestScopeRepository.Selector dbSel = new TestScopeRepository.Selector("p1", "TASK", "P-T-0001", 1, "ms1",
                TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT", "user:a", T0);
        when(scopes.selectorsOfMilestone("p1", "ms1")).thenReturn(Map.of(openTask, List.of(dbSel)));
        service.updateCaseInMilestone("p1", "ms1", active, none, true);
        verify(scopes).addMember(openTask, "p1", "ms1", active.id());
        service.updateCaseInMilestone("p1", "ms1", retired, none, true);
        verify(scopes).removeMember(openTask, retired.id());

        // checkSingleCaseReduction when all owners are closed -> no reduction
        when(scopes.ownersOfCaseInMilestone("p1", "ms1", active.id())).thenReturn(List.of(closedIssue));
        when(lookup.findAny(List.of("P-I-0001"))).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE,
                        new EntityLookupRepository.Found("P-I-0001", "p1", "VERIFIED", 1L, "t"))));
        assertThat(service.checkSingleCaseReduction("p1", "ms1", active, none, false, TestStanding.NOT_RUN).blocks())
                .isFalse();

        // checkSingleCaseReduction with mixed open/closed owners and kept case -> skipped
        when(scopes.ownersOfCaseInMilestone("p1", "ms1", active.id())).thenReturn(List.of(closedIssue, openTask));
        when(lookup.findAny(List.of("P-I-0001", "P-T-0001"))).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.ISSUE,
                        new EntityLookupRepository.Found("P-I-0001", "p1", "VERIFIED", 1L, "t")),
                new EntityLookupRepository.TypedFound(HistoryEntity.TASK,
                        new EntityLookupRepository.Found("P-T-0001", "p1", "ACTIVE", 1L, "t"))));
        assertThat(service.checkSingleCaseReduction("p1", "ms1", active, none, true, TestStanding.MET).blocks()).isFalse();

        // checkSingleCaseReduction with returnedAt present turning MET standing into unmet
        when(testGate.returnedAt(HistoryEntity.TASK, "P-T-0001")).thenReturn(Optional.of(T0));
        when(standings.ofScope("p1", "ms1", List.of(active.id()), T0)).thenReturn(Map.of(active.id(), TestStanding.NOT_RUN));
        when(scopes.memberCount(openTask)).thenReturn(2);
        TestScopes.ScopeReduction reduced = service.checkSingleCaseReduction("p1", "ms1", active, none, false, TestStanding.MET);
        assertThat(reduced.blocks()).isTrue();
        assertThat(reduced.unmetLost()).isEqualTo(1);

        // checkMilestoneReduction with returnedAt present
        when(scopes.membersOfMilestone("ms1")).thenReturn(Map.of(openTask, Set.of(active.id())));
        when(lookup.findAny(List.of("P-T-0001"))).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.TASK,
                        new EntityLookupRepository.Found("P-T-0001", "p1", "ACTIVE", 1L, "t"))));
        TestScopes.ScopeReduction msRed = service.checkMilestoneReduction("p1", "ms1", List.of(),
                Map.of(active.id(), TestStanding.MET));
        assertThat(msRed.blocks()).isTrue();
        assertThat(msRed.unmetLost()).isEqualTo(1);

        // a case that the rules still pick stays, whatever it owes since its owner was returned
        TestScopeRepository.Owner tagTask = new TestScopeRepository.Owner("TASK", "P-T-0002");
        TestScopeRepository.Selector tagSel = new TestScopeRepository.Selector("p1", "TASK", "P-T-0002", 1, "ms1",
                TestSelectorMode.INCLUDE, TestPatternKind.TAG, "FAST", "user:a", T0);
        when(scopes.ownersOfCaseInMilestone("p1", "ms1", active.id())).thenReturn(List.of(tagTask));
        when(lookup.findAny(List.of("P-T-0002"))).thenReturn(List.of(
                new EntityLookupRepository.TypedFound(HistoryEntity.TASK,
                        new EntityLookupRepository.Found("P-T-0002", "p1", "ACTIVE", 1L, "t"))));
        when(scopes.selectorsOfMilestone("p1", "ms1")).thenReturn(Map.of(tagTask, List.of(tagSel)));
        when(scopes.memberCount(tagTask)).thenReturn(2);
        when(testGate.returnedAt(HistoryEntity.TASK, "P-T-0002")).thenReturn(Optional.of(T0));
        when(standings.ofScope("p1", "ms1", List.of(active.id()), T0))
                .thenReturn(Map.of(active.id(), TestStanding.NOT_RUN));
        assertThat(service.checkSingleCaseReduction("p1", "ms1", active, Set.of("FAST"), true, TestStanding.MET).blocks()).isFalse();
        assertThat(service.checkSingleCaseReduction("p1", "ms1", active, none, true, TestStanding.MET).blocks())
                .as("the tag of the rule is taken away").isTrue();
        assertThat(service.hasUnmetReturnedOwner("p1", "ms1", active.id())).isTrue();
        when(scopes.membersOfMilestone("ms1")).thenReturn(Map.of(tagTask, Set.of(active.id(), "P-TC-UNIT-0009")));
        assertThat(service.unmetSinceReturn("p1", "ms1", Set.of(active.id()))).containsExactly(active.id());
        assertThat(service.unmetSinceReturn("p1", "ms1", Set.of("P-TC-UNIT-0077"))).as("a case no scope holds").isEmpty();

        // Once re-run after return yields MET, nothing is owed
        when(standings.ofScope("p1", "ms1", List.of(active.id()), T0))
                .thenReturn(Map.of(active.id(), TestStanding.MET));
        assertThat(service.hasUnmetReturnedOwner("p1", "ms1", active.id())).isFalse();
        assertThat(service.unmetSinceReturn("p1", "ms1", Set.of(active.id()))).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7790")
    @Test
    @DisplayName("a scope picks cases by number, by tag and by kind, and takes out those that an exclusion names")
    void aScopePicksByNumberTagAndKind() {
        TestCaseRepository.Case one = TestCases.active("P-TC-UNIT-0001", "p1");
        TestCaseRepository.Case two = TestCases.active("P-TC-UNIT-0002", "p1");
        TestCaseRepository.Case three = TestCases.active("P-TC-INT-0001", "p1");
        TestTagRepository tags = mock(TestTagRepository.class);
        TestTagRepository.Tag fast = new TestTagRepository.Tag("p1", "FAST", "fast", TestTagState.RETIRED, 1, "user:a", T0);
        when(tags.tagsOfCases("p1", List.of(one.id(), two.id(), three.id())))
                .thenReturn(Map.of(one.id(), List.of(fast), three.id(), List.of(fast)));
        TestScopes service = new TestScopes(mock(TestCaseRepository.class), tags, mock(TestScopeRepository.class),
                mock(EntityLookupRepository.class), mock(TestGate.class), mock(TestStandings.class));
        TestSelector number = include(TestPatternKind.CASE, two.id());
        TestSelector tag = include(TestPatternKind.TAG, "FAST");
        TestSelector notInt = new TestSelector(TestSelectorMode.EXCLUDE, TestPatternKind.KIND, "INT");
        List<TestCaseRepository.ScopeCandidate> all = TestCases.candidates(one, two, three);

        assertThat(service.select("p1", List.of(number), all)).containsExactly(two.id());
        assertThat(service.select("p1", List.of(tag), all)).containsExactlyInAnyOrder(one.id(), three.id());
        assertThat(service.select("p1", List.of(number, tag, notInt), all)).containsExactlyInAnyOrder(one.id(), two.id());
    }

    private static TestSelector include(TestPatternKind kind, String pattern) {
        return new TestSelector(TestSelectorMode.INCLUDE, kind, pattern);
    }
}
