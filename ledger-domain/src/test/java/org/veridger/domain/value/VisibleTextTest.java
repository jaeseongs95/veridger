// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/** The one policy of human-entered text. */
@VeridgerKind("UNIT")
class VisibleTextTest {

    private static ValidationIssue refusal(String raw, boolean multiLine) {
        return catchThrowableOfType(ValidationException.class, () -> VisibleText.text("f", raw, multiLine, true, 10))
                .issues().getFirst();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7830")
    @Test
    @DisplayName("a field of one line refuses control, format, surrogate, private-use, unassigned and separator characters with their code point")
    void oneLineRefusesTheDisallowedCharacters() {
        assertThat(VisibleText.text("f", "구현 v1 (\uD83D\uDD12)", false, true, 10)).isEqualTo("구현 v1 (\uD83D\uDD12)");
        for (String raw : List.of("a\tb", "a\nb", "a\rb", "a\u200Bb", "\u202EAdmin", "\uFEFFAdmin", "a\uD800b", "a\uE000b",
                "a\u0378b", "a\u2028b", "a\u2029b", "a\u0085b")) {
            ValidationIssue issue = refusal(raw, false);
            assertThat(issue.path()).as(raw).isEqualTo("f");
            assertThat(issue.reason()).as(raw).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        assertThat(refusal("\u202EAdmin", false).reasonArgs()).containsExactly("U+202E");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7831")
    @Test
    @DisplayName("the characters are checked before the edges are stripped: a control character alone or at an edge is refused, not trimmed into a blank or a clean value")
    void charactersAreCheckedBeforeStripping() {
        for (String raw : List.of("\t", "\n", "\u000B", "\u000C", "\u001C", "\u001F", "abc\u000B", "\u001Fabc", " \t ")) {
            assertThat(refusal(raw, false).reason()).as("one line %s", raw).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        for (String raw : List.of("\u000B", "\u001Fabc", "abc\u000C", "a\u0000")) {
            assertThat(refusal(raw, true).reason()).as("many lines %s", raw).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        assertThat(VisibleText.text("f", "\t\n \r\n", true, true)).isNull();
        assertThat(VisibleText.text("f", "\n\tabc\r\n", true, true)).isEqualTo("abc");
        assertThat(VisibleText.text("f", "\n\tabc\r\n", true, false)).isEqualTo("\n\tabc\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7832")
    @Test
    @DisplayName("white space, Hangul fillers, braille blanks, combining marks and variation selectors alone are blank; NFC and the length in code points apply")
    void blankNfcAndLength() {
        String hangulFiller = Character.toString(0x3164);
        String fillers = hangulFiller + Character.toString(0x115F) + Character.toString(0x1160)
                + Character.toString(0xFFA0);
        for (String raw : List.of("", " ", "\u00A0\u202F", "\u2007", "\u3000", fillers, Character.toString(0x2800), "\u034F",
                Character.toString(0x1D159), Character.toString(0x13441) + Character.toString(0x13442), "\u0301", Character.toString(0xFE0F))) {
            assertThat(VisibleText.text("f", raw, false, true)).as(raw).isNull();
        }
        assertThat(VisibleText.text("f", null, false, true)).isNull();
        assertThat(VisibleText.text("f", "\u00A0\u3000Alpha" + hangulFiller, false, true)).isEqualTo("Alpha");
        assertThat(VisibleText.text("f", " Alpha ", false, false)).isEqualTo(" Alpha ");
        assertThat(VisibleText.text("f", "E\u0301", false, true)).isEqualTo("É");
        String astral = "\uD83D\uDE80";
        assertThat(VisibleText.text("f", astral.repeat(10), false, true, 10)).isEqualTo(astral.repeat(10));
        ValidationIssue tooLong = refusal("x".repeat(11), false);
        assertThat(tooLong.reason()).isEqualTo(ValidationReason.MUST_BE_AT_MOST_CHARS);
        assertThat(tooLong.reasonArgs()).containsExactly("10");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7833")
    @Test
    @DisplayName("a text is made to fit in the order: line breaks, dropped characters, NFC, edges, clip, edges; edges and dropped characters take no room")
    void clippedKeepsTheVisibleText() {
        assertThat(VisibleText.clipped(null, false, 5)).isNull();
        assertThat(VisibleText.clipped("\u200B \u00A0" + Character.toString(0x3164), false, 5)).isNull();
        assertThat(VisibleText.clipped(" ".repeat(9) + "abcdef", false, 5)).isEqualTo("abcde");
        assertThat(VisibleText.clipped("\u0007".repeat(9) + "abc", false, 5)).isEqualTo("abc");
        assertThat(VisibleText.clipped("abcd efg", false, 5)).isEqualTo("abcd");
        assertThat(VisibleText.clipped("e\u0301".repeat(6), false, 5)).isEqualTo("é".repeat(5));
        assertThat(VisibleText.clipped("e\u200B\u0301", false, 5)).isEqualTo("é");
        assertThat(VisibleText.clipped("a\r\nb\tc", false, 9)).isEqualTo("a  b c");
        assertThat(VisibleText.clipped("a\r\nb\rc\td\u0000", true, 9)).isEqualTo("a\nb\nc\td");
        assertThat(VisibleText.clipped("\uD83D\uDE80".repeat(6), false, 5)).isEqualTo("\uD83D\uDE80".repeat(5));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7834")
    @Test
    @DisplayName("the visible length counts a run of invisible characters once and a combining mark not at all")
    void visibleLengthCountsWhatIsSeen() {
        String hangulFiller = Character.toString(0x3164);
        assertThat(VisibleText.visibleLength("")).isZero();
        assertThat(VisibleText.visibleLength(hangulFiller.repeat(5))).isZero();
        assertThat(VisibleText.visibleLength("line one\nline two")).isEqualTo(17);
        assertThat(VisibleText.visibleLength("a" + hangulFiller.repeat(20) + "b")).isEqualTo(3);
        assertThat(VisibleText.visibleLength("a" + "\u0302\u0323".repeat(10))).isEqualTo(1);
        assertThat(VisibleText.visibleLength("\uD83D\uDE80\uD83D\uDE80")).isEqualTo(2);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7835")
    @Test
    @DisplayName("a token is looked up without its invisible edges; a text with a character that is not allowed stays as it is")
    void tokenOfAClosedSet() {
        String hangulFiller = Character.toString(0x3164);
        assertThat(VisibleText.token(null)).isEmpty();
        assertThat(VisibleText.token("\u00A0" + hangulFiller)).isEmpty();
        assertThat(VisibleText.token("\u00A0ACTIVE" + hangulFiller)).isEqualTo("ACTIVE");
        assertThat(VisibleText.token("\tACTIVE")).isEqualTo("\tACTIVE");
        assertThat(VisibleText.token("\u202EACTIVE")).isEqualTo("\u202EACTIVE");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7836")
    @Test
    @DisplayName("a value is left out when it is missing or shows nothing; a control or format character is refused at its field and never taken for a blank")
    void blankIsJudgedAfterTheCharacters() {
        for (String blank : List.of("", " ", "\u00A0", Character.toString(0x3164))) {
            assertThat(VisibleText.isBlank("state", blank)).as(blank).isTrue();
        }
        assertThat(VisibleText.isBlank("state", null)).isTrue();
        assertThat(VisibleText.isBlank("state", " ACTIVE ")).isFalse();
        for (String raw : List.of("\t", " \n", "\u000B", "\u001F", "\u200B", "\u202E", "\uFEFF")) {
            ValidationIssue issue = catchThrowableOfType(ValidationException.class, () -> VisibleText.isBlank("state", raw))
                    .issues().getFirst();
            assertThat(issue.path()).isEqualTo("state");
            assertThat(issue.reason()).as(raw).isEqualTo(ValidationReason.CONTAINS_CONTROL_CHAR);
        }
        assertThat(VisibleText.token("\t")).as("a control character names no token, not even the empty one").isEqualTo("\t");
    }
}
