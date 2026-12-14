// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.rule.TestOutcome;
import org.veridger.domain.rule.TestPatternKind;
import org.veridger.domain.rule.TestSelector;
import org.veridger.domain.rule.TestSelector.Candidate;
import org.veridger.domain.rule.TestSelectorMode;
import org.veridger.domain.rule.TestStanding;
import org.veridger.domain.rule.TestTally;
import org.veridger.domain.value.ProjectCode;
import org.veridger.domain.value.TestCaseId;
import org.veridger.domain.value.TestCaseKey;
import org.veridger.domain.value.TestPlanRevId;
import org.veridger.domain.value.TestRunId;

class TestCaseDomainTest {

    private static ValidationReason reasonOf(Runnable call) {
        ValidationException caught = catchThrowableOfType(ValidationException.class, call::run);
        assertThat(caught).isNotNull();
        return caught.issues().getFirst().reason();
    }

    @Test
    @DisplayName("TCM-DOM-01 test ids carry the project code, their infix and a zero-padded number, and refuse other forms")
    void ids() {
        ProjectCode code = ProjectCode.of("VDG");
        assertThat(TestCaseId.of(code, 7).value()).isEqualTo("VDG-TC-000007");
        assertThat(TestPlanRevId.of(code, 12).value()).isEqualTo("VDG-TP-0012");
        assertThat(TestRunId.of(code, 12345).value()).isEqualTo("VDG-TR-12345");
        assertThat(TestCaseId.of("VDG-TC-000007").projectCode()).isEqualTo("VDG");
        for (String bad : List.of("VDG-TC-7", "VDG-T-000007", "vdg-TC-000007", "VDG-TC-00000x")) {
            assertThat(reasonOf(() -> TestCaseId.of(bad))).isEqualTo(ValidationReason.TEST_ID_FORMAT);
        }
        assertThat(reasonOf(() -> TestPlanRevId.of("VDG-TP-1"))).isEqualTo(ValidationReason.TEST_ID_FORMAT);
        assertThat(reasonOf(() -> TestRunId.of("VDG-TR-12"))).isEqualTo(ValidationReason.TEST_ID_FORMAT);
    }

    @Test
    @DisplayName("TCM-DOM-02 a case key is trimmed and put in NFC, and its hash is the SHA-256 of the normalized key")
    void keyNormalized() {
        TestCaseKey decomposed = TestCaseKey.of("  com.acme.CaféTest#ok  ", "cases[0].key");
        assertThat(decomposed.value()).isEqualTo("com.acme.CaféTest#ok");
        assertThat(decomposed.hash()).isEqualTo(TestCaseKey.of("com.acme.CaféTest#ok", "k").hash()).hasSize(64);
        assertThatThrownBy(() -> new TestCaseKey(" spaced ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("TCM-DOM-03 a case key over 512 bytes of UTF-8, blank, with a control or bidi character or a ledger id is refused")
    void keyRefused() {
        assertThat(TestCaseKey.of("가".repeat(170), "k").value()).hasSize(170);
        assertThat(reasonOf(() -> TestCaseKey.of("가".repeat(171), "k"))).isEqualTo(ValidationReason.TEST_KEY_TOO_LONG);
        assertThat(reasonOf(() -> TestCaseKey.of("   ", "k"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(reasonOf(() -> TestCaseKey.of(null, "k"))).isEqualTo(ValidationReason.REQUIRED);
        for (String bad : List.of("a" + (char) 0x0000 + "b", "a\tb", "a" + (char) 0x202E + "b",
                "a" + (char) 0x2066 + "b", "a" + (char) 0x200B + "b", "a" + (char) 0x2028 + "b")) {
            assertThat(reasonOf(() -> TestCaseKey.of(bad, "k"))).as(bad).isEqualTo(ValidationReason.TEST_KEY_CONTROL);
        }
        for (String bad : List.of("VDG-T-0001 passes", "covers PG_LEDGER-S-12", "x(VDG-TC-000001)", "VDG-VER-3")) {
            assertThat(reasonOf(() -> TestCaseKey.of(bad, "k"))).as(bad).isEqualTo(ValidationReason.TEST_KEY_LEDGER_ID);
        }
        assertThat(TestCaseKey.of("aVDG-T-0001", "k").value()).isEqualTo("aVDG-T-0001");
        assertThat(TestCaseKey.of("VDG-T-first", "k").value()).isEqualTo("VDG-T-first");
        assertThat(TestCaseKey.namesLedgerId("see VDG-ADR-7")).isTrue();
    }

    @Test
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

    @Test
    @DisplayName("TCM-DOM-06 a case is met by a pass, waived, or unmet, and passing on retry too often makes it unstable")
    void standing() {
        assertThat(TestStanding.of(TestOutcome.PASS, false, 4, false)).isEqualTo(TestStanding.MET);
        assertThat(TestStanding.of(TestOutcome.PASS, true, 2, false)).isEqualTo(TestStanding.MET);
        assertThat(TestStanding.of(TestOutcome.PASS, true, 3, false)).isEqualTo(TestStanding.UNSTABLE);
        assertThat(TestStanding.of(TestOutcome.PASS, true, 3, true)).isEqualTo(TestStanding.WAIVED);
        assertThat(TestStanding.of(null, false, 0, false)).isEqualTo(TestStanding.NOT_RUN);
        assertThat(TestStanding.of(TestOutcome.FAIL, false, 0, false)).isEqualTo(TestStanding.FAIL);
        assertThat(TestStanding.of(TestOutcome.FAIL, false, 0, true)).isEqualTo(TestStanding.WAIVED);
        assertThat(TestStanding.of(TestOutcome.ERROR, false, 0, false)).isEqualTo(TestStanding.ERROR);
        assertThat(TestStanding.of(TestOutcome.SKIP, false, 0, false)).isEqualTo(TestStanding.SKIP);
        TestTally tally = TestTally.of(List.of(TestStanding.MET, TestStanding.WAIVED, TestStanding.FAIL,
                TestStanding.NOT_RUN, TestStanding.UNSTABLE));
        assertThat(tally.unmet()).isEqualTo(3);
        assertThat(tally.satisfied()).isFalse();
        assertThat(tally.unmetSummary()).isEqualTo("not_run=1, fail=1, error=0, skip=0, unstable=1");
        assertThat(TestTally.of(List.of(TestStanding.MET, TestStanding.WAIVED)).satisfied()).isTrue();
        assertThat(TestTally.EMPTY.satisfied()).isFalse();
    }

    @Test
    @DisplayName("TCM-DOM-07 all test scopes stand outside legacy bundles, remain assignable, and test rows map to them")
    void scopes() {
        for (Scope bundle : List.of(Scope.ISSUE, Scope.SPEC, Scope.TASK, Scope.DELIVERABLE)) {
            assertThat(bundle.effectiveScopes())
                    .doesNotContain(Scope.TEST_SYNC, Scope.TEST_UPLOAD, Scope.TEST_SCOPE, Scope.TEST_REVIEW);
        }
        assertThat(Scope.TEST_SYNC.bundledScope()).isNull();
        assertThat(Scope.TEST_UPLOAD.bundledScope()).isNull();
        assertThat(Scope.TEST_SCOPE.bundledScope()).isNull();
        assertThat(Scope.TEST_REVIEW.bundledScope()).isNull();
        assertThat(Scope.assignable()).contains(Scope.TEST_SYNC, Scope.TEST_UPLOAD, Scope.TEST_SCOPE,
                Scope.TEST_REVIEW, Scope.VERIFY);
        assertThat(HistoryEntity.TEST_CASE.updateScope()).isEqualTo(Scope.TEST_SYNC);
        assertThat(HistoryEntity.TEST_PLAN.createScope()).isEqualTo(Scope.TEST_SYNC);
        assertThat(HistoryEntity.TEST_RUN.updateScope()).isEqualTo(Scope.TEST_UPLOAD);
        assertThat(HistoryEntity.TEST_SCOPE.updateScope()).isEqualTo(Scope.TEST_SCOPE);
    }
}
