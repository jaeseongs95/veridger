// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The text of the files that register a program with a service manager. */
@VeridgerKind("UNIT")
class ServiceFileTextTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7244")
    @Test
    @DisplayName("a systemd word is quoted, and what systemd would expand or end the word at is escaped")
    void escapesASystemdWord() {
        assertThat(ServiceFileText.systemdWord("/opt/a\\b\"c%d$e/java")).isEqualTo("\"/opt/a\\\\b\\\"c%%d$$e/java\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7245")
    @Test
    @DisplayName("the characters that XML reads as markup are escaped, and a character of two units stays whole")
    void escapesXmlText() {
        assertThat(ServiceFileText.xmlText("a&b<c>d\"e'f&amp;\uD83D\uDE00"))
                .isEqualTo("a&amp;b&lt;c&gt;d&quot;e&apos;f&amp;amp;\uD83D\uDE00");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7246")
    @ParameterizedTest
    @ValueSource(ints = {0x00, 0x01, '\t', '\n', '\r', 0x1F, 0x7F, 0x85, 0x9F, 0xD800, 0xDFFF, 0xFFFE, 0xFFFF})
    @DisplayName("both kinds of file refuse the same characters, without repeating the value")
    void bothRefuseTheSameCharacters(int character) {
        String value = "before" + (char) character + "after";
        String message = "a value of a service file must not contain a control character or half of a surrogate pair";

        assertThatThrownBy(() -> ServiceFileText.systemdWord(value))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(message);
        assertThatThrownBy(() -> ServiceFileText.xmlText(value))
                .isInstanceOf(IllegalArgumentException.class).hasMessage(message);
    }
}
