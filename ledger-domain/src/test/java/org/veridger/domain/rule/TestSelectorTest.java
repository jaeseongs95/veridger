// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.rule.TestSelector.Candidate;

/** The selectors that pick the test cases of a scope. */
@VeridgerKind("UNIT")
class TestSelectorTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7784")
    @Test
    @DisplayName("a selector matches the whole number, tag or kind of a case, and its text form names the mode, the kind and the pattern")
    void aSelectorMatchesTheWholeText() {
        Candidate login = new Candidate("ACME-TC-UNIT-0001", Set.of("smoke", "login"), "UNIT");

        TestSelector byNumber = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.CASE, "ACME-TC-UNIT-0001");
        assertThat(byNumber.matches(login)).isTrue();
        assertThat(byNumber.matches(new Candidate("ACME-TC-UNIT-00012", Set.of("smoke"), "UNIT"))).isFalse();
        assertThat(byNumber.matches(new Candidate("acme-tc-unit-0001", Set.of("smoke"), "UNIT"))).isFalse();
        assertThat(byNumber).hasToString("include case ACME-TC-UNIT-0001");

        TestSelector byTag = new TestSelector(TestSelectorMode.EXCLUDE, TestPatternKind.TAG, "smoke");
        assertThat(byTag.matches(login)).isTrue();
        assertThat(byTag.matches(new Candidate("ACME-TC-UNIT-0002", Set.of("smoke-2"), "UNIT"))).isFalse();
        assertThat(byTag.matches(new Candidate("smoke", Set.of(), "smoke"))).isFalse();
        assertThat(byTag).hasToString("exclude tag smoke");

        TestSelector byKind = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT");
        assertThat(byKind.matches(login)).isTrue();
        assertThat(byKind.matches(new Candidate("UNIT", Set.of("UNIT"), "E2E"))).isFalse();
        assertThat(byKind).hasToString("include kind UNIT");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2197")
    @DisplayName("TCM-DOM-04 a scope is what its includes select by number, tag and kind, minus its excludes")
    void selectors() {
        Candidate a = new Candidate("ACME-TC-UNIT-0001", Set.of("smoke"), "UNIT");
        Candidate b = new Candidate("ACME-TC-UNIT-0002", Set.of("slow"), "UNIT");
        Candidate c = new Candidate("ACME-TC-E2E-0001", Set.of(), "E2E");
        List<Candidate> plan = List.of(a, b, c);
        assertThat(TestSelector.select(List.of(
                new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT"),
                new TestSelector(TestSelectorMode.EXCLUDE, TestPatternKind.TAG, "slow")), plan, x -> x))
                .containsExactly(a);
        assertThat(TestSelector.select(List.of(
                new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.CASE, "ACME-TC-E2E-0001"),
                new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.TAG, "smoke")), plan, x -> x))
                .containsExactly(a, c);
        assertThat(TestSelector.select(List.of(
                new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT"),
                new TestSelector(TestSelectorMode.EXCLUDE, TestPatternKind.CASE, "ACME-TC-UNIT-0001")), plan, x -> x))
                .containsExactly(b);
        assertThat(TestSelector.select(List.of(
                new TestSelector(TestSelectorMode.EXCLUDE, TestPatternKind.TAG, "slow")), plan, x -> x)).isEmpty();
        assertThat(TestSelector.select(List.of(), plan, x -> x)).isEmpty();
    }
}
