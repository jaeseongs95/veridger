// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.rule.TestCasePriority;

/** The texts of a test case: limits, NFC and invisible characters. */
@VeridgerKind("UNIT")
class TestCaseTextTest {

    private static ValidationReason reasonOf(Runnable call) {
        ValidationException caught = catchThrowableOfType(ValidationException.class, call::run);
        assertThat(caught).isNotNull();
        return caught.issues().getFirst().reason();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5372")
    @DisplayName("TCM-DOM-08 TestCaseText enforces QA field rules, preserves ledger IDs in prose, and blocks control chars")
    void qaTextRules() {
        assertThat(TestCaseText.requiredKindCode(" UNIT ", "kind")).isEqualTo("UNIT");
        Map<@Nullable String, ValidationReason> refusedKinds = new LinkedHashMap<>();
        refusedKinds.put(null, ValidationReason.REQUIRED);
        refusedKinds.put("  ", ValidationReason.MUST_NOT_BE_BLANK);
        refusedKinds.put("unit", ValidationReason.TEST_CASE_KIND_FORMAT);
        refusedKinds.put("UNIT-1", ValidationReason.TEST_CASE_KIND_FORMAT);
        refusedKinds.forEach((kind, reason) -> assertThat(reasonOf(() -> TestCaseText.requiredKindCode(kind, "kind")))
                .as("%s", kind).isEqualTo(reason));

        assertThat(TestCaseText.requiredTitle("Verify APP-S-0063 login", "title"))
                .isEqualTo("Verify APP-S-0063 login");
        assertThat(reasonOf(() -> TestCaseText.requiredTitle("line1\nline2", "title")))
                .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(reasonOf(() -> TestCaseText.requiredTitle("a".repeat(301), "title")))
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        assertThat(TestCaseText.requiredPurpose("Line 1\r\n\tLine 2 (APP-I-0001)", "purpose"))
                .isEqualTo("Line 1\n\tLine 2 (APP-I-0001)");
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose(null, "purpose"))).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("  ", "purpose"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("bad\u202Ebidi", "purpose")))
                .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("a".repeat(2001), "purpose")))
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);

        assertThat(TestCaseText.optionalMultiLine("  ", "steps", TestCaseText.MAX_STEPS)).isNull();
        assertThat(TestCaseText.optionalSingleLine("  ", "framework", TestCaseText.MAX_FRAMEWORK)).isNull();
        assertThat(TestCaseText.optionalSingleLine(null, "framework", TestCaseText.MAX_FRAMEWORK)).isNull();
        assertThat(TestCaseText.optionalMultiLine(null, "steps", TestCaseText.MAX_STEPS)).isNull();
        assertThat(TestCaseText.optionalTestRef(null, "test_ref")).isNull();
        assertThat(TestCaseText.optionalTestRef("   ", "test_ref")).isNull();
        assertThat(Objects.requireNonNull(TestCaseText.optionalTestRef("pkg::m", "test_ref")).value()).isEqualTo("pkg::m");
        assertThat(TestCaseText.clipTitle(null)).isEmpty();
        assertThat(TestCaseText.clipPurpose(null)).isEmpty();
        assertThat(TestCaseText.clipTitle("a\u0007\u202Eb")).isEqualTo("ab");
        assertThat(TestCaseText.clipPurpose("a\u0000\u007F\u2066\u200Bb")).isEqualTo("ab");
        assertThat(reasonOf(() -> TestCaseText.requiredTitle(null, "title"))).isEqualTo(ValidationReason.REQUIRED);
        assertThat(reasonOf(() -> TestCaseText.requiredTitle("  ", "title"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("bad\u007Fdel", "purpose"))).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("bad\u2066lri", "purpose"))).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("bad\u2028ls", "purpose"))).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(TestCaseText.optionalPriority(" P1 ", "priority")).isEqualTo(TestCasePriority.P1);
        assertThat(TestCaseText.optionalPriority(" ", "priority")).isNull();
        assertThat(TestCaseText.optionalTestRef(" ", "test_ref")).isNull();
        assertThat(Objects.requireNonNull(TestCaseText.optionalTestRef("com.acme.A.test()", "test_ref")).value()).isEqualTo("com.acme.A.test()");
        assertThat(TestCaseText.manualRefKey("VDG-TC-MANUAL-0001")).isEqualTo("manual:VDG-TC-MANUAL-0001");
        assertThat(TestCaseText.clipTitle("a\nb\tc\u202Ed" + "x".repeat(350))).hasSize(300);
        assertThat(TestCaseText.clipPurpose("a\r\nb\u202Ec" + "x".repeat(2100))).hasSize(2000);
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-5377")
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
        String nfc = "é";
        assertThat(TestCaseText.requiredTitle(nfd, "title")).isEqualTo(nfc);
        assertThat(TestCaseText.requiredPurpose(nfd, "purpose")).isEqualTo(nfc);

        // Emoji with variation selector (visible base glyph + VS16) stays accepted
        String vs16 = Character.toString(0xFE0F);
        String hangulFiller = Character.toString(0x3164);
        String brailleBlank = Character.toString(0x2800);
        assertThat(TestCaseText.requiredTitle("❤" + vs16 + " heart", "title")).isEqualTo("❤" + vs16 + " heart");

        // All 11 invisible/filler/standalone-mark inputs + combined edge/mark inputs rejected with MUST_NOT_BE_BLANK
        List<String> invisibleInputs = List.of(
                "\u00A0", "\u202F", "\u2007", "\u3000",
                hangulFiller, Character.toString(0x115F), Character.toString(0x1160), Character.toString(0xFFA0),
                brailleBlank, "\u034F", vs16,
                " \u00A0" + hangulFiller + brailleBlank + "\u034F" + vs16 + " ");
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
            assertThat(VisibleText.text("name", inv, false, true)).isNull();
            assertThat(org.veridger.domain.model.GrantPreset.normalizeNameKey(inv)).isEmpty();
        }
        // GrantPreset filler consistency with visible name
        assertThat(org.veridger.domain.model.GrantPreset.normalizeNameKey("admin" + hangulFiller))
                .isEqualTo(org.veridger.domain.model.GrantPreset.normalizeNameKey("admin"));
        assertThat(TestCaseText.requiredTitle("\u00A0hello" + hangulFiller, "title")).isEqualTo("hello");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7822")
    @Test
    @DisplayName("a control character at an edge of a test case text is refused with CONTAINS_CONTROL_CHAR, never stripped away; white space only is MUST_NOT_BE_BLANK")
    void controlCharactersAtEdgesAreRefused() {
        for (String raw : List.of("title\u000B", "\u001Ftitle", "\ttitle", "title\r", "\t", "\u000B", "\u001C\u001D")) {
            ValidationException title = catchThrowableOfType(ValidationException.class,
                    () -> TestCaseText.requiredTitle(raw, "title"));
            assertThat(title.issues().getFirst().reason()).as("title %s", raw).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
            assertThat(title.issues().getFirst().path()).isEqualTo("title");
            assertThat(reasonOf(() -> TestCaseKey.of(raw, "test_ref"))).as("test_ref %s", raw)
                    .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        for (String raw : List.of("purpose\u000B", "\u001Fpurpose", "\u000C", "purpose\u0085")) {
            assertThat(reasonOf(() -> TestCaseText.requiredPurpose(raw, "purpose"))).as("purpose %s", raw)
                    .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        assertThat(catchThrowableOfType(ValidationException.class, () -> TestCaseText.requiredTitle("\u001Ftitle", "title"))
                .issues().getFirst().reasonArgs()).containsExactly("U+001F");
        assertThat(reasonOf(() -> TestCaseText.requiredPurpose("\t\n \n", "purpose"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        assertThat(TestCaseText.requiredPurpose("\n\tStep one\n", "purpose")).isEqualTo("Step one");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7823")
    @Test
    @DisplayName("a kind code is refused with CONTAINS_CONTROL_CHAR when it holds a control or format character, also at an edge; invisible edges are trimmed")
    void kindCodeFollowsTheVisibleTextPolicy() {
        String hangulFiller = Character.toString(0x3164);
        assertThat(TestCaseText.requiredKindCode("\u00A0UNIT" + hangulFiller, "kind")).isEqualTo("UNIT");
        assertThat(reasonOf(() -> TestCaseText.requiredKindCode(hangulFiller, "kind"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        for (String raw : List.of("\tUNIT\n", "\u202EUNIT", "UNIT\uFEFF", "UN\u200BIT", "\u001FUNIT", "\t")) {
            assertThat(reasonOf(() -> TestCaseText.requiredKindCode(raw, "kind"))).as(raw)
                    .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7824")
    @Test
    @DisplayName("a title and a purpose made from an older text keep the text behind leading invisible or dropped characters, in NFC")
    void clippedTextsKeepTheVisibleText() {
        assertThat(TestCaseText.clipTitle(" ".repeat(300) + "abc")).isEqualTo("abc");
        assertThat(TestCaseText.clipTitle(Character.toString(0x3164).repeat(300) + "abc")).isEqualTo("abc");
        assertThat(TestCaseText.clipTitle("a\r\nb")).isEqualTo("a b");
        assertThat(TestCaseText.clipTitle("e\u200B\u0301")).isEqualTo("é");
        assertThat(TestCaseText.clipPurpose("\n".repeat(2000) + "abc")).isEqualTo("abc");
        assertThat(TestCaseText.clipPurpose("a\r\nb\rc")).isEqualTo("a\nb\nc");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7825")
    @Test
    @DisplayName("priority and the codes of the tags of a case follow one rule for every channel: the exact priority token, blank tags refused, any number of tags, sorted and once each")
    void priorityAndTagsRule() {
        assertThat(TestCaseText.optionalPriority("\u00A0P2\u3000", "priority")).isEqualTo(TestCasePriority.P2);
        assertThat(TestCaseText.optionalPriority(null, "priority")).isNull();
        assertThat(reasonOf(() -> TestCaseText.optionalPriority("p1", "priority"))).isEqualTo(ValidationReason.UNKNOWN_VALUE);
        assertThat(reasonOf(() -> TestCaseText.optionalPriority("P1\t", "priority")))
                .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);

        assertThat(TestCaseText.tagCodes("tags", null)).isNull();
        assertThat(TestCaseText.tagCodes("tags", List.of())).isEmpty();
        assertThat(TestCaseText.tagCodes("tags", List.of("B", " A ", "B"))).containsExactly("A", "B");
        ValidationException blank = catchThrowableOfType(ValidationException.class,
                () -> TestCaseText.tagCodes("cases[0].tags", List.of("A", "   ")));
        assertThat(blank.issues().getFirst().path()).isEqualTo("cases[0].tags[1]");
        assertThat(blank.issues().getFirst().reason()).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
        for (String raw : List.of("\tSMOKE", "\uFEFFSMOKE", "\uFEFF", "SMOKE\u2028", "SMO\u202EKE")) {
            assertThat(reasonOf(() -> TestCaseText.tagCodes("tags", List.of(raw)))).as(raw)
                    .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        List<String> many = IntStream.range(0, 300).mapToObj(i -> "TAG_WITH_A_LONG_CODE_" + i).toList();
        assertThat(TestCaseText.tagCodes("tags", many)).hasSize(300);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7826")
    @Test
    @DisplayName("a new tag has a code of 1 to 32 upper-case letters, digits and underscores after a letter, and a name of one line of at most 200 characters without a comma")
    void theCodeAndTheNameOfATag() {
        for (String code : List.of("A", "SMOKE", "E2E_WEB", "A".repeat(32))) {
            assertThat(TestCaseText.requiredTagCode(" " + code + " ", "code")).isEqualTo(code);
        }
        for (String code : List.of("smoke", "1ST", "_A", "A-B", "A B", "로그인", "A".repeat(33))) {
            assertThat(reasonOf(() -> TestCaseText.requiredTagCode(code, "code"))).as(code)
                    .isEqualTo(ValidationReason.TEST_CASE_KIND_FORMAT);
        }
        String longest = "\uD83D\uDE80".repeat(TestCaseText.MAX_TAG_NAME);
        assertThat(TestCaseText.requiredTagName(" 느린 시험 ", "name")).isEqualTo("느린 시험");
        assertThat(TestCaseText.requiredTagName(longest, "name")).isEqualTo(longest);
        assertThat(reasonOf(() -> TestCaseText.requiredTagName(longest + "a", "name")))
                .isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(reasonOf(() -> TestCaseText.requiredTagName("a,b", "name"))).isEqualTo(ValidationReason.MUST_MATCH);
        assertThat(reasonOf(() -> TestCaseText.requiredTagName("  ", "name"))).isEqualTo(ValidationReason.MUST_NOT_BE_BLANK);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7827")
    @Test
    @DisplayName("a test reference of a control character is refused, not taken for none")
    void aControlCharacterIsNoMissingReference() {
        assertThat(TestCaseText.optionalTestRef("\u00A0", "test_ref")).isNull();
        assertThat(reasonOf(() -> TestCaseText.optionalTestRef("\t", "test_ref"))).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
    }
}
