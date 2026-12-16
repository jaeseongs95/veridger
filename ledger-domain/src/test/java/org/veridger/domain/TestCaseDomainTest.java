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
import org.veridger.domain.rule.TestCasePriority;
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
import org.veridger.domain.value.TestCaseText;
import org.veridger.domain.value.TestRunId;

class TestCaseDomainTest {

    private static ValidationReason reasonOf(Runnable call) {
        ValidationException caught = catchThrowableOfType(ValidationException.class, call::run);
        assertThat(caught).isNotNull();
        return caught.issues().getFirst().reason();
    }

    @Test
    @DisplayName("TCM-DOM-01 test ids carry the project code, kind code, and zero-padded number, and refuse other forms")
    void ids() {
        ProjectCode code = ProjectCode.of("VDG");
        assertThat(TestCaseId.of(code, "UNIT", 7).value()).isEqualTo("VDG-TC-UNIT-0007");
        assertThat(TestCaseId.of(code, "MANUAL", 12345).value()).isEqualTo("VDG-TC-MANUAL-12345");
        assertThat(TestRunId.of(code, 12345).value()).isEqualTo("VDG-TR-12345");
        assertThat(TestCaseId.of("VDG-TC-UNIT-0007").projectCode()).isEqualTo("VDG");
        assertThat(TestCaseId.of("VDG-TC-UNIT-0007").kindCode()).isEqualTo("UNIT");
        assertThat(TestCaseId.isValid("VDG-TC-UNIT-0007")).isTrue();
        assertThat(TestCaseId.isValid("VDG-TC-000007")).isFalse();
        assertThat(TestCaseId.isValid(null)).isFalse();
        assertThat(TestCaseId.isPreV17Format("VDG-TC-000007")).isTrue();
        assertThat(TestCaseId.isPreV17Format("VDG-TC-UNIT-0007")).isFalse();
        assertThat(TestCaseId.isPreV17Format(null)).isFalse();
        for (String bad : List.of("VDG-TC-7", "VDG-TC-000007", "VDG-TC-UNIT-7", "VDG-TC-unit-0007",
                "VDG-T-000007", "vdg-TC-UNIT-0007", "VDG-TC-UNIT-000x")) {
            assertThat(reasonOf(() -> TestCaseId.of(bad))).isEqualTo(ValidationReason.TEST_ID_FORMAT);
        }
        assertThatThrownBy(() -> TestCaseId.of(code, "UNIT", 0)).isInstanceOf(IllegalArgumentException.class);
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
        for (String bad : List.of("VDG-T-0001 passes", "covers PG_LEDGER-S-12", "x(VDG-TC-000001)",
                "x(VDG-TC-UNIT-0001)", "VDG-VER-3")) {
            assertThat(reasonOf(() -> TestCaseKey.of(bad, "k"))).as(bad).isEqualTo(ValidationReason.TEST_KEY_LEDGER_ID);
        }
        assertThat(TestCaseKey.of("aVDG-T-0001", "k").value()).isEqualTo("aVDG-T-0001");
        assertThat(TestCaseKey.of("VDG-T-first", "k").value()).isEqualTo("VDG-T-first");
        assertThat(TestCaseKey.namesLedgerId("see VDG-ADR-7")).isTrue();
        assertThat(TestCaseKey.namesLedgerId("see APP-TC-SEC-0042")).isTrue();
        assertThat(TestCaseKey.withoutLedgerIds("covers APP-TC-SEC-0042 and VDG-TC-000001"))
                .isEqualTo("covers [id] and [id]");
    }

    @Test
    @DisplayName("TCM-DOM-08 TestCaseText enforces QA field rules, preserves ledger IDs in prose, and blocks control chars")
    void qaTextRules() {
        assertThat(TestCaseText.requiredKindCode(" UNIT ", "kind")).isEqualTo("UNIT");
        assertThat(reasonOf(() -> TestCaseText.requiredKindCode(null, "kind"))).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reasonOf(() -> TestCaseText.requiredKindCode("  ", "kind"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(reasonOf(() -> TestCaseText.requiredKindCode("unit", "kind"))).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);
        assertThat(reasonOf(() -> TestCaseText.requiredKindCode("UNIT-1", "kind"))).isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);

        assertThat(TestCaseText.requiredTitle("Verify APP-S-0063 login", "title"))
                .isEqualTo("Verify APP-S-0063 login");
        assertThat(reasonOf(() -> TestCaseText.requiredTitle("line1\nline2", "title")))
                .isEqualTo(ValidationReason.TEST_TEXT_CONTROL);
        assertThat(reasonOf(() -> TestCaseText.requiredTitle("a".repeat(301), "title")))
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        assertThat(TestCaseText.requiredPurpose("Line 1\r\n\tLine 2 (APP-I-0001)", "purpose"))
                .isEqualTo("Line 1\n\tLine 2 (APP-I-0001)");
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose(null, "purpose"))).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("  ", "purpose"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("bad\u202Ebidi", "purpose")))
                .isEqualTo(ValidationReason.TEST_TEXT_CONTROL);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("a".repeat(2001), "purpose")))
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        assertThat(TestCaseText.optionalMultiLine("  ", "steps", TestCaseText.MAX_STEPS)).isNull();
        assertThat(TestCaseText.optionalSingleLine("  ", "framework", TestCaseText.MAX_FRAMEWORK)).isNull();
        assertThat(TestCaseText.optionalSingleLine(null, "framework", TestCaseText.MAX_FRAMEWORK)).isNull();
        assertThat(TestCaseText.optionalMultiLine(null, "steps", TestCaseText.MAX_STEPS)).isNull();
        assertThat(TestCaseText.optionalTestRef(null, "test_ref")).isNull();
        assertThat(TestCaseText.optionalTestRef("   ", "test_ref")).isNull();
        assertThat(TestCaseText.optionalTestRef("pkg::m", "test_ref").value()).isEqualTo("pkg::m");
        assertThat(TestCaseText.clipTitle(null)).isEmpty();
        assertThat(TestCaseText.clipPurpose(null)).isEmpty();
        assertThat(TestCaseText.clipTitle("a\u0007\u202Eb")).isEqualTo("ab");
        assertThat(TestCaseText.clipPurpose("a\u0000\u007F\u2066\u200Bb")).isEqualTo("ab");
        assertThat(reasonOf(() -> TestCaseText.requiredTitle(null, "title"))).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reasonOf(() -> TestCaseText.requiredTitle("  ", "title"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("bad\u007Fdel", "purpose"))).isEqualTo(ValidationReason.TEST_TEXT_CONTROL);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("bad\u2066lri", "purpose"))).isEqualTo(ValidationReason.TEST_TEXT_CONTROL);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("bad\u2028ls", "purpose"))).isEqualTo(ValidationReason.TEST_TEXT_CONTROL);
        assertThat(TestCaseText.optionalPriority(" p1 ", "priority")).isEqualTo(TestCasePriority.P1);
        assertThat(TestCaseText.optionalPriority(" ", "priority")).isNull();
        assertThat(TestCaseText.optionalTestRef(" ", "test_ref")).isNull();
        assertThat(TestCaseText.optionalTestRef("com.acme.A.test()", "test_ref").value()).isEqualTo("com.acme.A.test()");
        assertThat(TestCaseText.refKey("VDG-TC-MANUAL-0001", null)).isEqualTo("manual:VDG-TC-MANUAL-0001");
        assertThat(TestCaseText.refKey("VDG-TC-UNIT-0001", "abc")).isEqualTo("abc");
        assertThat(TestCaseText.clipTitle("a\nb\tc\u202Ed" + "x".repeat(350))).hasSize(300);
        assertThat(TestCaseText.clipPurpose("a\r\nb\u202Ec" + "x".repeat(2100))).hasSize(2000);
    }

    @Test
    @DisplayName("TCM-DOM-09 TestCaseText enforces exact codepoint boundaries (including emoji), NFC normalization, and invisible/filler character rejection across text helpers")
    void qaTextBoundariesNfcAndInvisibleGlyphGuards() {
        // Exact code point boundaries for ASCII and supplementary-plane emoji (UTF-16 surrogate pairs)
        String emoji = "\uD83D\uDE80"; // U+1F680 ROCKET (2 UTF-16 chars, 1 code point)
        assertThat(TestCaseText.requiredTitle("a".repeat(TestCaseText.MAX_TITLE), "title")).hasSize(TestCaseText.MAX_TITLE);
        assertThat(TestCaseText.requiredTitle(emoji.repeat(TestCaseText.MAX_TITLE), "title"))
                .satisfies(s -> assertThat(s.codePointCount(0, s.length())).isEqualTo(TestCaseText.MAX_TITLE));
        assertThat(reasonOf(() -> TestCaseText.requiredTitle(emoji.repeat(TestCaseText.MAX_TITLE + 1), "title")))
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        assertThat(TestCaseText.requiredPurpose("p".repeat(TestCaseText.MAX_PURPOSE), "purpose"))
                .hasSize(TestCaseText.MAX_PURPOSE);
        assertThat(TestCaseText.requiredPurpose(emoji.repeat(TestCaseText.MAX_PURPOSE), "purpose"))
                .satisfies(s -> assertThat(s.codePointCount(0, s.length())).isEqualTo(TestCaseText.MAX_PURPOSE));
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose(emoji.repeat(TestCaseText.MAX_PURPOSE + 1), "purpose")))
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        assertThat(TestCaseText.optionalMultiLine("c".repeat(TestCaseText.MAX_PRECONDITIONS), "preconditions",
                TestCaseText.MAX_PRECONDITIONS)).hasSize(TestCaseText.MAX_PRECONDITIONS);
        assertThat(reasonOf(() -> TestCaseText.optionalMultiLine("c".repeat(TestCaseText.MAX_PRECONDITIONS + 1),
                "preconditions", TestCaseText.MAX_PRECONDITIONS))).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        assertThat(TestCaseText.optionalMultiLine("s".repeat(TestCaseText.MAX_STEPS), "steps", TestCaseText.MAX_STEPS))
                .hasSize(TestCaseText.MAX_STEPS);
        assertThat(reasonOf(() -> TestCaseText.optionalMultiLine("s".repeat(TestCaseText.MAX_STEPS + 1), "steps",
                TestCaseText.MAX_STEPS))).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        assertThat(TestCaseText.optionalMultiLine("e".repeat(TestCaseText.MAX_EXPECTED_RESULT), "expected_result",
                TestCaseText.MAX_EXPECTED_RESULT)).hasSize(TestCaseText.MAX_EXPECTED_RESULT);
        assertThat(reasonOf(() -> TestCaseText.optionalMultiLine("e".repeat(TestCaseText.MAX_EXPECTED_RESULT + 1),
                "expected_result", TestCaseText.MAX_EXPECTED_RESULT)))
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        // NFD input is normalized to NFC
        String nfd = "e\u0301";
        String nfc = "\u00e9";
        assertThat(TestCaseText.requiredTitle(nfd, "title")).isEqualTo(nfc);
        assertThat(TestCaseText.requiredPurpose(nfd, "purpose")).isEqualTo(nfc);

        // Emoji with variation selector (visible base glyph + VS16) stays accepted
        assertThat(TestCaseText.requiredTitle("\u2764\uFE0F heart", "title")).isEqualTo("\u2764\uFE0F heart");

        // All 11 invisible/filler/standalone-mark inputs + combined edge/mark inputs rejected with MUST_NOT_BE_BLANK
        List<String> invisibleInputs = List.of(
                "\u00A0", "\u202F", "\u2007", "\u3000",
                "\u3164", "\u115F", "\u1160", "\uFFA0",
                "\u2800", "\u034F", "\uFE0F",
                " \u00A0\u3164\u2800\u034F\uFE0F ");
        for (String inv : invisibleInputs) {
            assertThat(reasonOf(() -> TestCaseText.requiredTitle(inv, "title")))
                    .as("title rejects invisible input").isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
            assertThat(reasonOf(() -> TestCaseText.requiredPurpose(inv, "purpose")))
                    .as("purpose rejects invisible input").isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
            assertThat(reasonOf(() -> TestCaseKey.of(inv, "test_ref")))
                    .as("test_ref rejects invisible input").isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
            assertThat(TestCaseText.optionalSingleLine(inv, "framework", TestCaseText.MAX_FRAMEWORK)).isNull();
            assertThat(TestCaseText.optionalMultiLine(inv, "steps", TestCaseText.MAX_STEPS)).isNull();
            assertThat(TestCaseText.optionalTestRef(inv, "test_ref")).isNull();
            assertThat(TestCaseText.optionalPriority(inv, "priority")).isNull();
            assertThat(TestCaseText.clipTitle(inv)).isEmpty();
            assertThat(TestCaseText.clipPurpose(inv)).isEmpty();
            assertThat(org.veridger.domain.model.GrantPreset.stripUnicodeWhitespace(inv)).isEmpty();
            assertThat(org.veridger.domain.model.GrantPreset.normalizeNameKey(inv)).isEmpty();
        }
        // GrantPreset filler consistency with visible name
        assertThat(org.veridger.domain.model.GrantPreset.normalizeNameKey("admin\u3164"))
                .isEqualTo(org.veridger.domain.model.GrantPreset.normalizeNameKey("admin"));
        assertThat(TestCaseText.requiredTitle("\u00A0hello\u3164", "title")).isEqualTo("hello");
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
