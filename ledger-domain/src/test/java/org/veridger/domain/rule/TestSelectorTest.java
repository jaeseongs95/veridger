// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.rule;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.rule.TestSelector.Candidate;

/** The selectors that pick the test cases of a scope. */
class TestSelectorTest {

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.value.TestManagementDomainBoundaryTest.testSelectorHandlesNullMetadataTrailingStarGlobsAndToString()")
    void testSelectorHandlesNullMetadataTrailingStarGlobsAndToString() {
        TestSelector tagSelector = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.TAG, "smoke");
        assertThat(tagSelector.matches(new TestSelector.Candidate("pkg.A.t()", "src/A.java", null))).isFalse();
        assertThat(tagSelector.matches(new TestSelector.Candidate("pkg.A.t()", "src/A.java", List.of("unit")))).isFalse();
        assertThat(tagSelector.matches(new TestSelector.Candidate("pkg.A.t()", "src/A.java", List.of("smoke")))).isTrue();
        assertThat(tagSelector.toString()).isEqualTo("include tag smoke");

        TestSelector pathSelector = new TestSelector(TestSelectorMode.EXCLUDE, TestPatternKind.PATH, "src/it/");
        assertThat(pathSelector.matches(new TestSelector.Candidate("pkg.A.t()", null, List.of()))).isFalse();
        assertThat(pathSelector.matches(new TestSelector.Candidate("pkg.A.t()", "src/unit/A.java", List.of()))).isFalse();
        assertThat(pathSelector.matches(new TestSelector.Candidate("pkg.A.t()", "src/it/A.java", List.of()))).isTrue();
        assertThat(pathSelector.toString()).isEqualTo("exclude path src/it/");

        TestSelector trailingStars = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.GLOB, "pkg.A**");
        assertThat(trailingStars.matches(new TestSelector.Candidate("pkg.A", null, List.of()))).isTrue();
        assertThat(trailingStars.matches(new TestSelector.Candidate("pkg.A.more", null, List.of()))).isTrue();

        TestSelector trailingLiteralAfterStar = new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.GLOB, "pkg.A*Z");
        assertThat(trailingLiteralAfterStar.matches(new TestSelector.Candidate("pkg.A", null, List.of()))).isFalse();

        // Manual test cases have null test_ref (key) and can be matched by KIND or TAG without NPE
        TestSelector.Candidate manual = new TestSelector.Candidate(null, null, List.of("release"), "MANUAL");
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KEY, "pkg.A").matches(manual)).isFalse();
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.PREFIX, "pkg.").matches(manual)).isFalse();
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.GLOB, "*").matches(manual)).isFalse();
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "MANUAL").matches(manual)).isTrue();
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "UNIT").matches(manual)).isFalse();
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KIND, "MANUAL")
                .matches(new TestSelector.Candidate("pkg.A", null, List.of(), null))).isFalse();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TestCaseDomainTest.selectors()")
    @DisplayName("TCM-DOM-04 selectors match by key, prefix, glob, tag and path, and a scope is its includes minus its excludes")
    void selectors() {
        Candidate a = new Candidate("com.acme.LoginTest#ok", "src/test/login/LoginTest.java", Set.of("smoke"));
        Candidate b = new Candidate("com.acme.LoginTest#slow", "src/test/login/LoginTest.java", Set.of("slow"));
        Candidate c = new Candidate("com.acme.CartTest#ok", "src/test/cart/CartTest.java", Set.of());
        List<Candidate> plan = List.of(a, b, c);
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KEY, "com.acme.LoginTest#ok").matches(a))
                .isTrue();
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.KEY, "com.acme.LoginTest").matches(a))
                .isFalse();
        assertThat(TestSelector.select(List.of(
                new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.PREFIX, "com.acme.Login"),
                new TestSelector(TestSelectorMode.EXCLUDE, TestPatternKind.TAG, "slow")), plan, x -> x))
                .containsExactly(a);
        assertThat(TestSelector.select(List.of(
                new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.GLOB, "com.*Test#o?")), plan, x -> x))
                .containsExactly(a, c);
        assertThat(TestSelector.select(List.of(
                new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.PATH, "src/test/cart/")), plan, x -> x))
                .containsExactly(c);
        assertThat(TestSelector.select(List.of(
                new TestSelector(TestSelectorMode.EXCLUDE, TestPatternKind.TAG, "slow")), plan, x -> x)).isEmpty();
        assertThat(TestSelector.select(List.of(), plan, x -> x)).isEmpty();
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.TestCaseDomainTest.globLinear()")
    @DisplayName("TCM-DOM-05 a glob of many stars stays linear and matches only whole keys")
    void globLinear() {
        String key = "a".repeat(5000) + "b";
        String pattern = "*a".repeat(200) + "*c";
        long start = System.nanoTime();
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.GLOB, pattern)
                .matches(new Candidate(key, null, null))).isFalse();
        assertThat(System.nanoTime() - start).isLessThan(2_000_000_000L);
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.GLOB, "*b")
                .matches(new Candidate(key, null, null))).isTrue();
        assertThat(new TestSelector(TestSelectorMode.INCLUDE, TestPatternKind.GLOB, "a")
                .matches(new Candidate("ab", null, null))).isFalse();
    }
}
