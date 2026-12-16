// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestIngestState;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestSelectorMode;

class TestManagementDomainBoundaryTest {

    @Test
    void testCaseKeyConstructorAndControlCategoryChecksEnforceNormalizationAndSafety() {
        assertThatThrownBy(() -> new TestCaseKey(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TestCaseKey("")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TestCaseKey(" padded ")).isInstanceOf(IllegalArgumentException.class);
        // NFD decomposed e + combining acute accent is not NFC
        assertThatThrownBy(() -> new TestCaseKey("te\u0301st")).isInstanceOf(IllegalArgumentException.class);

        assertThat(TestCaseKey.namesLedgerId(null)).isFalse();
        assertThat(TestCaseKey.namesLedgerId("plain.Suite.case()")).isFalse();
        assertThat(TestCaseKey.namesLedgerId("refers to ACME-I-0042")).isTrue();

        // Every disallowed Unicode general category in controlling(cp):
        // CONTROL, FORMAT, SURROGATE, UNASSIGNED, PRIVATE_USE, LINE_SEPARATOR, PARAGRAPH_SEPARATOR
        for (String bad : List.of(
                "a\u0007b",
                "a\u202Eb",
                "a\uD800b",
                "a\u0378b",
                "a\uE000b",
                "a\u2028b",
                "a\u2029b")) {
            assertThatThrownBy(() -> TestCaseKey.of(bad, "key"))
                    .isInstanceOf(ValidationException.class)
                    .satisfies(e -> assertThat(((ValidationException) e).issues().getFirst().reason())
                            .isEqualTo(ValidationReason.TEST_KEY_CONTROL));
        }
    }

    @Test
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
    void testIdentifiersValidateNullExtractProjectCodeAndExposeIngestStateTokens() {
        assertThatThrownBy(() -> TestRunId.of(null)).isInstanceOf(ValidationException.class);
        assertThat(TestRunId.of(ProjectCode.of("ACME"), 7).projectCode()).isEqualTo("ACME");

        assertThatThrownBy(() -> TestCaseId.of(null)).isInstanceOf(ValidationException.class);
        assertThat(TestCaseId.of(ProjectCode.of("ACME"), "UNIT", 42).projectCode()).isEqualTo("ACME");
        assertThat(TestCaseId.of(ProjectCode.of("ACME"), "UNIT", 42).kindCode()).isEqualTo("UNIT");

        for (TestIngestState state : TestIngestState.values()) {
            assertThat(state.token()).isEqualTo(state.name());
        }
    }
}
