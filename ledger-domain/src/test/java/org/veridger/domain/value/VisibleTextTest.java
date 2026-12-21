// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.domain.value;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationIssue;
import org.veridger.domain.error.ValidationReason;

/** The one policy of human-entered text. */
class VisibleTextTest {

    private static ValidationIssue refusal(String raw, boolean multiLine) {
        return catchThrowableOfType(ValidationException.class, () -> VisibleText.text("f", raw, multiLine, true, 10))
                .issues().getFirst();
    }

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

    @Test
    @DisplayName("white space, Hangul fillers, braille blanks, combining marks and variation selectors alone are blank; NFC and the length in code points apply")
    void blankNfcAndLength() {
        String hangulFiller = Character.toString(0x3164);
        String fillers = hangulFiller + Character.toString(0x115F) + Character.toString(0x1160)
                + Character.toString(0xFFA0);
        for (String raw : List.of("", " ", "\u00A0\u202F", "\u3000", fillers, Character.toString(0x2800), "\u034F",
                "\u0301", Character.toString(0xFE0F))) {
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
}
