// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.write;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.tests.TestStandings;
import org.veridger.apptest.TestCases;
import org.veridger.database.repository.EntityLookupRepository;
import org.veridger.database.repository.TestCaseRepository;
import org.veridger.database.repository.TestScopeDropRepository;
import org.veridger.database.repository.TestScopeRepository;
import org.veridger.database.repository.TestTagRepository;
import org.veridger.domain.rule.TestCaseState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestTagState;

@VeridgerKind("UNIT")
class TestScopesUnitTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5840")
    @Test
    @DisplayName("TestScopes handles empty selectors, retired cases and incremental updates")
    void testScopesBoundaryPaths() {
        TestCaseRepository cases = mock(TestCaseRepository.class);
        TestTagRepository tags = mock(TestTagRepository.class);
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        EntityLookupRepository lookup = mock(EntityLookupRepository.class);
        TestStandings standings = mock(TestStandings.class);
        TestGate testGate = mock(TestGate.class);
        TestScopes service = new TestScopes(cases, tags, scopes, mock(TestScopeDropRepository.class), lookup, testGate, standings);

        TestCaseRepository.Case active = TestCases.active("P-TC-UNIT-0001", "p1");
        Set<String> none = Set.of();
        TestCaseRepository.Case retired = TestCases.of("P-TC-UNIT-0002", "p1", TestCaseState.RETIRED);
        TestSelector sel = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT");
        assertThat(TestScopes.matchesSingle(List.of(), active, none)).isFalse();
        assertThat(TestScopes.matchesSingle(List.of(sel), retired, none)).isFalse();
        assertThat(TestScopes.matchesSingle(List.of(sel), active, none)).isTrue();

        // updateCaseInMilestone removes when disabled or retired, adds when active & enabled
        TestScopeRepository.Owner openTask = new TestScopeRepository.Owner("TASK", "P-T-0001");
        TestScopeRepository.Link dbSel = new TestScopeRepository.Link("p1", "TASK", "P-T-0001", 1, "ms1",
                TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT", null, null, null, null, "user:a", T0);
        when(scopes.linksOfMilestone("p1", "ms1")).thenReturn(Map.of(openTask, List.of(dbSel)));
        service.updateCaseInMilestone("p1", "ms1", active, none, true);
        verify(scopes).addMember(openTask, "p1", "ms1", active.id());
        when(scopes.ownersOfCases("p1", List.of(retired.id()))).thenReturn(Map.of(retired.id(), List.of(openTask)));
        service.updateCaseInMilestone("p1", "ms1", retired, none, true);
        verify(scopes).removeMember(openTask, retired.id());

    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8329")
    @Test
    @DisplayName("a change of one case writes only the scopes whose membership changes: nothing is deleted for a scope that does "
            + "not hold the case")
    void onlyChangedMembershipsAreWritten() {
        TestScopeRepository scopes = mock(TestScopeRepository.class);
        TestScopes service = new TestScopes(mock(TestCaseRepository.class), mock(TestTagRepository.class), scopes,
                mock(TestScopeDropRepository.class), mock(EntityLookupRepository.class), mock(TestGate.class),
                mock(TestStandings.class));
        TestCaseRepository.Case active = TestCases.active("P-TC-UNIT-0001", "p1");
        TestScopeRepository.Owner gains = new TestScopeRepository.Owner("TASK", "P-T-0001");
        TestScopeRepository.Owner keeps = new TestScopeRepository.Owner("TASK", "P-T-0002");
        TestScopeRepository.Owner loses = new TestScopeRepository.Owner("TASK", "P-T-0003");
        TestScopeRepository.Owner never = new TestScopeRepository.Owner("TASK", "P-T-0004");
        when(scopes.linksOfMilestone("p1", "ms1")).thenReturn(Map.of(gains, List.of(kindRule(gains, "UNIT")),
                keeps, List.of(kindRule(keeps, "UNIT")), loses, List.of(kindRule(loses, "INT")),
                never, List.of(kindRule(never, "INT"))));
        when(scopes.ownersOfCases("p1", List.of(active.id()))).thenReturn(Map.of(active.id(), List.of(keeps, loses)));

        service.updateCaseInMilestone("p1", "ms1", active, Set.of(), true);

        // what is read to find the changes is free; the writes are the behaviour
        verify(scopes).addMember(gains, "p1", "ms1", active.id());
        verify(scopes).removeMember(loses, active.id());
        verify(scopes, times(1)).addMember(any(), any(), any(), any());
        verify(scopes, times(1)).removeMember(any(), any());
    }

    private static TestScopeRepository.Link kindRule(TestScopeRepository.Owner owner, String kind) {
        return new TestScopeRepository.Link("p1", owner.entity(), owner.id(), 1, "ms1", TestSelectorMode.INCLUDE,
                TestPatternKind.KIND, kind, null, null, null, null, "user:a", Instant.EPOCH);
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
                mock(TestScopeDropRepository.class),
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
