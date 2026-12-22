// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.domain.DomainFixtures;
import org.veridger.domain.Expect;
import org.veridger.domain.error.ValidationCode;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;
import org.veridger.domain.model.HistoryEntry;
import org.veridger.domain.rule.ActorAssurance;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.HistoryEntity;
import org.veridger.domain.rule.HistoryOp;

/** DOM-008, DOM-041: the audit reason of a change. */
class ReasonTest {

    private static HistoryEntry create(String reason) {
        return new HistoryEntry(null, DomainFixtures.NOW, AuthorId.OWNER, Channel.AUTHOR.login(),
                ActorAssurance.DECLARED, HistoryEntity.ISSUE, "E2E-I-0001", HistoryOp.CREATE, null, null,
                JsonDocument.EMPTY_OBJECT, null, reason, null, null, null,
                new OperationKey(UUID.randomUUID().toString()), null, null);
    }

    @DisplayName("DOM-008: reason length counts characters after trim")
    @Test
    @VeridgerCase(testRef = "org.veridger.domain.IdentityTest.dom008_reasonLengthCountsCharactersAfterTrim()")
    void dom008_reasonLengthCountsCharactersAfterTrim() {
        assertThat(Reason.of("x".repeat(10)).text()).hasSize(10);
        assertThat(Reason.of("x".repeat(1000)).text()).hasSize(1000);
        assertThat(Reason.of("가".repeat(10)).text()).hasSize(10);
        assertThat(Reason.of("  " + "x".repeat(10) + "  ").text()).isEqualTo("x".repeat(10));
        for (String bad : List.of("x".repeat(9), "x".repeat(1001), "x".repeat(9) + "   ", "", "          ")) {
            Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> Reason.of(bad));
        }
        Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> Reason.of(null));
    }

    @Test
    @VeridgerCase(testRef = "org.veridger.domain.ValueKnowledgeTest.reasonBoundsAreOnePlace()")
    @DisplayName("DOM-041 the reason rule lives in Reason")
    void reasonBoundsAreOnePlace() {
        assertThat(Reason.validated("  " + "x".repeat(Reason.MIN) + "  ")).isEqualTo("x".repeat(Reason.MIN));
        Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> Reason.validated("x".repeat(Reason.MIN - 1)));
        Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> Reason.validated("x".repeat(Reason.MAX + 1)));
        Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> Reason.validated(null));
        for (int length : new int[] {Reason.MIN - 1, Reason.MIN, Reason.MAX, Reason.MAX + 1}) {
            String reason = "x".repeat(length);
            if (length >= Reason.MIN && length <= Reason.MAX) {
                assertThat(create(reason).reason()).isEqualTo(reason);
            } else {
                Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> create(reason));
            }
        }
    }

    @Test
    @DisplayName("a reason follows the one rule of human-entered text: control and bidirectional characters are CONTAINS_CONTROL_CHAR, invisible characters do not count, NFC and LF are stored")
    void reasonFollowsTheVisibleTextRule() {
        for (String bad : List.of("\u202E" + "x".repeat(10), "x".repeat(10) + "\u0007", "x".repeat(10) + "\u000B",
                "\u001F" + "x".repeat(10), "x".repeat(5) + "\u200B" + "x".repeat(5))) {
            var caught = (ValidationException) Expect.failsWith(ValidationCode.REASON_INVALID, () -> Reason.validated(bad));
            ValidationIssue issue = caught.issues().getFirst();
            assertThat(issue.path()).as(bad).isEqualTo("reason");
            assertThat(issue.reason()).as(bad).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        String hangulFiller = Character.toString(0x3164);
        String brailleBlank = Character.toString(0x2800);
        String fillerMix = "\u3000" + Character.toString(0x115F) + Character.toString(0x1160)
                + Character.toString(0xFFA0) + "\u034F";
        for (String blank : List.of(hangulFiller.repeat(10), "\u00A0".repeat(12), brailleBlank.repeat(10),
                "\u0301".repeat(10), fillerMix.repeat(3))) {
            var caught = (ValidationException) Expect.failsWith(ValidationCode.REASON_INVALID, () -> Reason.validated(blank));
            assertThat(caught.issues().getFirst().reason()).as(blank).isEqualTo(ValidationReason.MUST_BE_CHARS_RANGE);
        }
        assertThat(Reason.validated(hangulFiller + " " + "e\u0301".repeat(10) + "\r\nend \u00A0")).isEqualTo("é".repeat(10) + "\nend");
        assertThat(Reason.validated("line one\tand\nline two")).isEqualTo("line one\tand\nline two");

        var waiver = (ValidationException) Expect.failsWith(ValidationCode.VALIDATION_FAILED,
                () -> Reason.validated("rules_waived_reason", "x".repeat(10) + "\u2066"));
        assertThat(waiver.issues().getFirst().path()).isEqualTo("rules_waived_reason");
        assertThat(waiver.issues().getFirst().reasonArgs()).containsExactly("U+2066");
    }

    @Test
    @DisplayName("invisible characters inside a reason and combining marks do not fill it up to its least length")
    void invisibleCharactersDoNotFillAReasonUp() {
        String hangulFiller = Character.toString(0x3164);
        for (String bad : List.of("a" + hangulFiller.repeat(20) + "b", "abc" + " ".repeat(20) + "def",
                "short" + Character.toString(0x17B4).repeat(10), "x" + "\u0302\u0323".repeat(10),
                "ok" + Character.toString(0xFE0F).repeat(12))) {
            var caught = (ValidationException) Expect.failsWith(ValidationCode.REASON_INVALID, () -> Reason.validated(bad));
            assertThat(caught.issues().getFirst().reason()).as(bad).isEqualTo(ValidationReason.MUST_BE_CHARS_RANGE);
        }
        assertThat(Reason.validated("four words are here")).isEqualTo("four words are here");
        Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> Reason.validated("x".repeat(990) + " ".repeat(20) + "y"));
    }

    @Test
    @DisplayName("a history entry stored before the rule on invisible characters can still be read")
    void aStoredReasonStaysReadable() {
        String stored = "a" + Character.toString(0x3164).repeat(20) + "b";
        assertThat(create(stored).reason()).isEqualTo(stored);
        Expect.assertFailsWith(ValidationCode.REASON_INVALID, () -> Reason.of(stored));
    }
}
