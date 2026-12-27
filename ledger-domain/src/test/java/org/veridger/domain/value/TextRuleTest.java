// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.veridger.testing.Refusals.refusal;

import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.CommonCode;
import org.veridger.domain.model.Deliverable;
import org.veridger.domain.model.IssueCase;
import org.veridger.domain.rule.CheckResult;
import org.veridger.domain.rule.CodeDirection;
import org.veridger.domain.rule.CodeGroup;
import org.veridger.domain.rule.CodeState;
import org.veridger.domain.rule.DeliverableTarget;

/** DOM-029, DOM-033: the limits and the normalization of the free texts. */
@VeridgerKind("UNIT")
class TextRuleTest {

    private static ValidationIssue onlyIssue(Throwable failure) {
        assertThat(failure).isInstanceOf(ValidationException.class);
        List<ValidationIssue> issues = ((ValidationException) failure).issues();
        assertThat(issues).hasSize(1);
        return issues.getFirst();
    }

    private static IssueCase observed(@Nullable String observation, @Nullable String evidence) {
        return IssueCase.observe(1L, IssueId.of("E2E-I-0001"), observation, evidence, null, DomainFixtures.NOW,
                AuthorId.OWNER, DomainFixtures.NOW);
    }

    @DisplayName("DOM-029: in-range text passes and out-of-range text fails VALIDATION_FAILED; Korean text counts characters")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2226")
    void dom029_limitsAtTheBoundaries() {
        for (TextRule rule : new TextRule[] {TextRule.TITLE, TextRule.SYMPTOM, TextRule.ROOT_CAUSE, TextRule.SUMMARY,
                TextRule.ACCEPTANCE_CRITERIA, TextRule.PURPOSE, TextRule.SUCCESS_CONDITION, TextRule.ORIGIN_QUOTE,
                TextRule.OBSERVATION, TextRule.EVIDENCE, TextRule.SOURCE_QUOTE,
                TextRule.GRANT_NOTE, TextRule.DELIVERABLE_REF, TextRule.LOCATION}) {
            assertThat(rule.optional("x".repeat(rule.max()))).hasSize(rule.max());
            assertThat(rule.optional("가".repeat(rule.max()))).hasSize(rule.max());
            assertThatThrownBy(() -> rule.optional("x".repeat(rule.max() + 1)))
                    .satisfies(refusal(rule.path(), ValidationReason.MUST_BE_AT_MOST_CHARS, Integer.toString(rule.max())));
        }
        assertThat(TextRule.TITLE.max()).isEqualTo(300);
        assertThat(TextRule.SYMPTOM.max()).isEqualTo(4000);
        assertThat(TextRule.SUMMARY.max()).isEqualTo(4000);
        assertThat(TextRule.ACCEPTANCE_CRITERIA.max()).isEqualTo(4000);
        assertThat(TextRule.ORIGIN_QUOTE.max()).isEqualTo(2000);
        assertThat(TextRule.EVIDENCE.max()).isEqualTo(2000);
        assertThat(TextRule.GRANT_NOTE.max()).isEqualTo(500);
        assertThat(TextRule.DELIVERABLE_REF.max()).isEqualTo(300);
        assertThat(TextRule.LOCATION.max()).isEqualTo(300);
        assertThat(TextRule.DELIVERABLE_REF.path()).isEqualTo("deliverable_ref");
        assertThat(TextRule.LOCATION.path()).isEqualTo("location");
        assertThat(TextRule.DELIVERABLE_REF.required("  " + "r".repeat(300) + "  ")).as("the limit is of the trimmed text")
                .hasSize(300);
        assertThatThrownBy(() -> TextRule.TITLE.required("")).satisfies(refusal("title", ValidationReason.REQUIRED));
        assertThat(TextRule.CHECK_REF.optional("   ")).isNull();
        assertThat(TextRule.CHECK_REF.optional(" run-1 ")).isEqualTo("run-1");
        assertThat(Sha256.of("b".repeat(64)).hex()).hasSize(64);
        for (String bad : List.of("b".repeat(63), "b".repeat(65), "B".repeat(64))) {
            assertThatThrownBy(() -> Sha256.of(bad)).satisfies(refusal("sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, "64"));
        }
        assertThatThrownBy(() -> Evidence.of("https://x", "b".repeat(63)))
                .satisfies(refusal("sha256", ValidationReason.MUST_BE_LOWER_CASE_HEX, "64"));
        // check_result requires check_ref
        Expect.assertNotStorable(Deliverable.record(1L, DeliverableTarget.ISSUE, "E2E-I-0001", CodeValue.of("CODE_PATCH"),
                "ref-1", null, "summary", "  ", CheckResult.PASSED, null, null, AuthorId.OWNER, DomainFixtures.NOW),
                        "check_ref", ValidationReason.REQUIRED_WHEN_SET);
    }

    @DisplayName("DOM-029: the shortest value, the blank value and the path of a limit failure")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2228")
    void dom029_shortestBlankAndPathOfTheLimits() {
        assertThat(TextRule.TITLE.required("x")).isEqualTo("x");
        assertThat(TextRule.TITLE.required("x".repeat(300))).hasSize(300);
        ValidationIssue tooLong = onlyIssue(Expect.invalid(() -> TextRule.TITLE.required("x".repeat(301))));
        assertThat(tooLong.path()).isEqualTo("title");
        assertThat(tooLong.reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(tooLong.reasonArgs()).containsExactly("300");
        for (String empty : new String[] {"", "   "}) {
            ValidationIssue blank = onlyIssue(Expect.invalid(() -> TextRule.TITLE.required(empty)));
            assertThat(blank.path()).isEqualTo("title");
            assertThat(blank.reason()).isEqualTo(ValidationReason.REQUIRED);
        }
        // Korean and supplementary characters count as one character each, not as bytes or UTF-16 units
        assertThat(TextRule.TITLE.required("가".repeat(300))).hasSize(300);
        String emoji = new String(Character.toChars(0x1F600));
        assertThat(TextRule.TITLE.required(emoji.repeat(300)).codePointCount(0, emoji.repeat(300).length()))
                .isEqualTo(300);
        assertThatThrownBy(() -> TextRule.TITLE.required("가".repeat(301)))
                .satisfies(refusal("title", ValidationReason.MUST_BE_AT_MOST_CHARS, "300"));
        assertThatThrownBy(() -> TextRule.TITLE.required(emoji.repeat(301)))
                .satisfies(refusal("title", ValidationReason.MUST_BE_AT_MOST_CHARS, "300"));

        assertThat(observed("x", null).observation()).isEqualTo("x");
        assertThat(observed("x".repeat(4000), null).observation()).hasSize(4000);
        ValidationIssue observationTooLong = onlyIssue(Expect.invalid(() -> observed("x".repeat(4001), null)));
        assertThat(observationTooLong.path()).isEqualTo("observation");
        assertThat(observationTooLong.reasonArgs()).containsExactly("4000");
        for (String empty : new @Nullable String[] {"", "   ", null}) {
            ValidationIssue blank = onlyIssue(Expect.invalid(() -> observed(empty, null)));
            assertThat(blank.path()).isEqualTo("observation");
            assertThat(blank.reason()).isEqualTo(ValidationReason.REQUIRED);
        }

        assertThat(observed("o", "e").evidence()).isEqualTo("e");
        assertThat(observed("o", "e".repeat(2000)).evidence()).hasSize(2000);
        ValidationIssue evidenceTooLong = onlyIssue(Expect.invalid(() -> observed("o", "e".repeat(2001))));
        assertThat(evidenceTooLong.path()).isEqualTo("evidence");
        assertThat(evidenceTooLong.reasonArgs()).containsExactly("2000");
        assertThat(observed("o", "  ").evidence()).as("blank optional evidence is absent").isNull();
        for (TextRule quote : new TextRule[] {TextRule.ORIGIN_QUOTE, TextRule.SOURCE_QUOTE}) {
            assertThat(quote.optional("q".repeat(2000))).hasSize(2000);
            assertThat(onlyIssue(Expect.invalid(() -> quote.optional("q".repeat(2001)))).path())
                    .isEqualTo(quote.path());
        }
        assertThat(TextRule.GRANT_NOTE.optional("n".repeat(500))).hasSize(500);
        assertThat(onlyIssue(Expect.invalid(() -> TextRule.GRANT_NOTE.optional("n".repeat(501)))).path())
                .isEqualTo("grant_note");
        // evidence_sha256: 63 and 65 characters and upper case are refused with the path of the digest
        for (String bad : List.of("b".repeat(63), "b".repeat(65), "B".repeat(64))) {
            assertThat(onlyIssue(Expect.invalid(() -> Sha256.of(bad))).path()).isEqualTo("sha256");
        }
    }

    @DisplayName("DOM-033: text normalisation")
    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2229")
    void dom033_textNormalisation() {
        for (String blank : new @Nullable String[] {"", "   ", null}) {
            assertThat(TextRule.SOURCE_QUOTE.optional(blank)).isNull();
            assertThatThrownBy(() -> TextRule.TITLE.required(blank)).satisfies(refusal("title", ValidationReason.REQUIRED));
        }
        assertThat(TextRule.TITLE.optional(" x ")).isEqualTo(" x ");
        assertThat(TextRule.EVIDENCE.optional(" x ")).isEqualTo("x");
        assertThat(Evidence.of("  ", null).provided()).isFalse();
        assertThat(Evidence.of("", null)).isEqualTo(Evidence.NONE);
        for (String blank : new String[] {"", "   ", "\u3000"}) {
            Evidence emptyAttachment = Evidence.of(null, null, blank);
            assertThat(emptyAttachment.provided()).as("blank attachmentId '%s'", blank).isFalse();
            assertThat(emptyAttachment.attachmentId()).isNull();
            assertThat(emptyAttachment).isEqualTo(Evidence.NONE);
            assertThat(new Evidence(null, null, blank)).isEqualTo(Evidence.NONE);
        }
        Evidence withAttachment = Evidence.of(null, null, "  att-42  ");
        assertThat(withAttachment.provided()).isTrue();
        assertThat(withAttachment.attachmentId()).isEqualTo("att-42");
        assertThat(Evidence.of(null, null, Character.toString(0x3164))).isEqualTo(Evidence.NONE);
        assertThat(onlyIssue(Expect.invalid(() -> Evidence.of(null, null, "\u202Eatt-42"))).path()).isEqualTo("attachment_id");
        assertThat(onlyIssue(Expect.invalid(() -> Evidence.of(null, null, "\t\n"))).reason())
                .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        assertThat(onlyIssue(Expect.invalid(() -> Evidence.of("https://x", "\t"))).path()).isEqualTo("sha256");
        assertThat(Evidence.of("https://x", "   ").sha256()).isNull();
        assertThat(Evidence.of("https://x", "a".repeat(64)).sha256()).isEqualTo(Sha256.of("a".repeat(64)));
        CommonCode code = new CommonCode(CodeGroup.ISSUE_CATEGORY, CodeValue.of("DESIGN"), "설계", null, "설명", " ",
                25, CodeState.ACTIVE, null, AuthorId.OWNER);
        assertThat(code.direction()).as("no direction is the canonical order").isEqualTo(CodeDirection.CANONICAL);
        assertThat(code.nameEn()).isEqualTo("설계");
        assertThat(code.descriptionEn()).isEqualTo("설명");
        assertThat(ValidationCode.VALIDATION_FAILED.token()).isEqualTo("VALIDATION_FAILED");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2152")
    void theOriginReferenceHoldsALongImportedValue() {
        assertThat(TextRule.ORIGIN_REF.max()).isEqualTo(20000);
        assertThat(TextRule.ORIGIN_REF.optional("o".repeat(9408))).hasSize(9408);
        assertThat(TextRule.ORIGIN_REF.optional("o".repeat(20000))).hasSize(20000);
        assertThatThrownBy(() -> TextRule.ORIGIN_REF.optional("o".repeat(20001)))
                .satisfies(refusal("origin_ref", ValidationReason.MUST_BE_AT_MOST_CHARS, "20000"));
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2155")
    void theLimitsLeaveRoomForImportedValues() {
        assertThat(TextRule.CHECK_REF.max()).isEqualTo(2000);
        assertThat(TextRule.CHECK_REF.optional("r".repeat(2000))).hasSize(2000);
        assertThatThrownBy(() -> TextRule.CHECK_REF.optional("r".repeat(2001)))
                .satisfies(refusal("check_ref", ValidationReason.MUST_BE_AT_MOST_CHARS, "2000"));
        ValidationException refused = (ValidationException) Expect.invalid(
                () -> TextRule.CHECK_REF.optional("r".repeat(2001)));
        assertThat(refused.issues().getFirst().reasonArgs()).containsExactly("2000");
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2154")
    @DisplayName("A stored milestone name holds the rule exactly when required() would store it unchanged")
    void aStoredNameHoldsTheRuleExactlyWhenRequiredKeepsIt() {
        for (String name : new String[] {"1.0", "v 1.0", "m".repeat(100), "\uD83D\uDE80".repeat(100)}) {
            assertThat(TextRule.MILESTONE_NAME.isNormalized(name)).as(name).isTrue();
            assertThat(TextRule.MILESTONE_NAME.required(name)).isEqualTo(name);
        }
        for (String name : new @Nullable String[] {null, "", "   ", " 1.0", "1.0 ", "1.0\u3000", "\t1.0", "m".repeat(101)}) {
            assertThat(TextRule.MILESTONE_NAME.isNormalized(name)).as(String.valueOf(name)).isFalse();
        }
        assertThat(TextRule.SUMMARY.isNormalized(" kept as typed ")).as("a rule that does not trim").isTrue();
    }

    @Test
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-2262")
    @DisplayName("normalized strips Unicode white space of a trimmed field as optional does, keeps an untrimmed field and checks no length")
    void normalizedIsTheNormalizationOfOptional() {
        String padded = "　  v1.0 " + Character.toString(0x3164) + "　";
        assertThat(TextRule.MILESTONE_NAME.normalized(padded)).isEqualTo("v1.0")
                .isEqualTo(TextRule.MILESTONE_NAME.optional(padded));
        assertThat(TextRule.MILESTONE_NAME.normalized(null)).isNull();
        assertThat(TextRule.MILESTONE_NAME.normalized("　  ")).isNull();
        assertThat(TextRule.TITLE.normalized(" a ")).isEqualTo(" a ");
        assertThat(TextRule.MILESTONE_NAME.normalized("Cafe\u0301")).isEqualTo("Café")
                .isEqualTo(TextRule.MILESTONE_NAME.optional("Cafe\u0301"));

        String tooLong = "m".repeat(TextRule.MILESTONE_NAME.max() + 1);
        assertThat(TextRule.MILESTONE_NAME.normalized(" " + tooLong + " ")).isEqualTo(tooLong);
        ValidationIssue refused = onlyIssue(Expect.invalid(() -> TextRule.MILESTONE_NAME.optional(tooLong)));
        assertThat(refused.path()).isEqualTo(TextRule.MILESTONE_NAME.path());
        assertThat(refused.reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(refused.reasonArgs()).containsExactly("100");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7828")
    @DisplayName("every free text follows the one visible-text policy: invisible-only is blank, control and bidirectional "
            + "characters are refused, a one-line field refuses line breaks, a many-line field stores CR LF as LF")
    @Test
    void theFreeTextsFollowTheVisibleTextPolicy() {
        // a value without a visible glyph is blank: optional gives null, required is refused as REQUIRED
        String hangulFiller = Character.toString(0x3164);
        for (String invisible : List.of(hangulFiller, "\u00a0\u2007",
                Character.toString(0x115F) + Character.toString(0x1160), Character.toString(0x2800), "\u0301")) {
            assertThat(TextRule.SYMPTOM.optional(invisible)).isNull();
            assertThat(onlyIssue(Expect.invalid(() -> TextRule.TITLE.required(invisible))).reason())
                    .isEqualTo(ValidationReason.REQUIRED);
            assertThat(TextRule.PURPOSE.givenOrEmpty(invisible)).isEmpty();
        }
        // control, format (bidirectional), private-use and unassigned characters are refused in every field
        for (TextRule rule : TextRule.values()) {
            for (int cp : new int[] {0x0000, 0x0007, 0x001B, 0x0085, 0x202E, 0x2066, 0x200B, 0xE000, 0x0378}) {
                String text = "a" + new String(Character.toChars(cp)) + "b";
                ValidationIssue issue = onlyIssue(Expect.invalid(() -> rule.optional(text)));
                assertThat(issue.path()).as(rule + " " + cp).isEqualTo(rule.path());
                assertThat(issue.reason()).as(rule + " " + cp).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
                assertThat(issue.reasonArgs()).containsExactly(String.format(Locale.ROOT, "U+%04X", cp));
            }
        }
        // a field of one line refuses line breaks and tabs; a field of many lines keeps LF and TAB and stores CR LF and CR as LF
        for (String broken : List.of("a\nb", "a\r\nb", "a\tb", "a\u2028b")) {
            assertThat(onlyIssue(Expect.invalid(() -> TextRule.TITLE.required(broken))).reason())
                    .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        assertThat(TextRule.TITLE.lines()).isEqualTo(TextRule.Lines.ONE);
        assertThat(TextRule.SYMPTOM.lines()).isEqualTo(TextRule.Lines.MANY);
        assertThat(TextRule.SYMPTOM.required("a\r\nb\rc\n\td")).isEqualTo("a\nb\nc\n\td");
        // a trimmed field strips the invisible edges too (Hangul filler, ideographic space)
        assertThat(TextRule.MILESTONE_NAME.required(hangulFiller + " 1.0 \u3000")).isEqualTo("1.0");
        assertThat(TextRule.MILESTONE_NAME.isNormalized("1.0")).isTrue();
        assertThat(TextRule.MILESTONE_NAME.isNormalized(hangulFiller + "1.0")).isFalse();
        assertThat(TextRule.TITLE.isNormalized("a\u202Eb")).isFalse();
        // Korean and emoji stay as they are; combining text is stored in Unicode NFC
        assertThat(TextRule.TITLE.required("가나 e\u0301 " + new String(Character.toChars(0x1F600))))
                .isEqualTo("가나 é " + new String(Character.toChars(0x1F600)));
        assertThat(TextRule.MILESTONE_NAME.isNormalized("Cafe\u0301")).isFalse();
    }

    @DisplayName("a text that may fit a field is refused for a character no field may hold, whatever its length, and is none when it "
            + "is only too long or blank")
    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8073")
    @Test
    void aFittingTextIsRefusedForItsCharactersBeforeItsLength() {
        int max = TextRule.MILESTONE_NAME.max();
        for (String text : List.of("m".repeat(max - 1) + "\u202E", "m".repeat(max) + "\u202E", "\u202E" + "m".repeat(max + 1))) {
            ValidationIssue issue = onlyIssue(Expect.invalid(() -> TextRule.MILESTONE_NAME.fitting("milestone", text)));
            assertThat(issue.path()).isEqualTo("milestone");
            assertThat(issue.reason()).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
            assertThat(issue.reasonArgs()).containsExactly("U+202E");
        }
        assertThat(TextRule.MILESTONE_NAME.fitting("milestone", "m".repeat(max + 1))).isNull();
        assertThat(TextRule.MILESTONE_NAME.fitting("milestone", " \u3000")).isNull();
        assertThat(TextRule.MILESTONE_NAME.fitting("milestone", null)).isNull();
        assertThat(TextRule.MILESTONE_NAME.fitting("milestone", " " + "m".repeat(max) + " ")).isEqualTo("m".repeat(max));
        assertThat(TextRule.MILESTONE_NAME.fitting("milestone", "Cafe\u0301")).isEqualTo("Café");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7829")
    @DisplayName("a control character at an edge of a trimmed field is refused with CONTAINS_CONTROL_CHAR, never stripped away")
    @Test
    void controlCharactersAtEdgesAreRefused() {
        for (String raw : List.of("v1.0\t", "\tv1.0", "\u000Bv1.0", "v1.0\u001F", "\u001C", "\t", "v1.0\n")) {
            ValidationIssue issue = onlyIssue(Expect.invalid(() -> TextRule.MILESTONE_NAME.optional(raw)));
            assertThat(issue.path()).as(raw).isEqualTo("milestone_name");
            assertThat(issue.reason()).as(raw).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        for (String raw : List.of("\u000Bnote", "note\u000C", "\u001Fnote")) {
            assertThat(onlyIssue(Expect.invalid(() -> TextRule.OBSERVATION.optional(raw))).reason()).as(raw)
                    .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        assertThat(TextRule.OBSERVATION.optional("\n\tnote\n")).isEqualTo("note");
        assertThat(onlyIssue(Expect.invalid(() -> TextRule.TITLE.required("\t"))).reason())
                .isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
    }
}
