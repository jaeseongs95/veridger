// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The quoting of the words of a command in the one command line text of Windows ({@link WindowsCommandLine}). */
@VeridgerKind("UNIT")
class WindowsCommandLineTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7290")
    @Test
    @DisplayName("the Windows command line is refused for a command without arguments and for an argument with a NUL character")
    void refusesInvalidCommandArguments() {
        assertThatThrownBy(() -> WindowsCommandLine.of(List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("empty");
        for (String refused : List.of("bad\0arg", "\0leading")) {
            assertThatThrownBy(() -> WindowsCommandLine.of(List.of("ok", refused))).as(refused)
                    .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("NUL");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7291")
    @Test
    @DisplayName("only an empty word and a word with whitespace or a quote are quoted, even where a word ends with a backslash; in quotes, the quotes and the backslashes before a quote or the end are escaped")
    void formatsComplexWindowsQuotingEdges() {
        assertThat(WindowsCommandLine.of(List.of(
                "C:\\Windows\\System32\\cmd.exe",
                "a\\\\\"b",
                "a\\\\ b",
                "\"",
                "\"\"",
                "\\\\ ",
                " ",
                "\t",
                "",
                "C:\\Program Files\\",
                "path\\")))
                .isEqualTo("C:\\Windows\\System32\\cmd.exe "
                        + "\"a\\\\\\\\\\\"b\" "
                        + "\"a\\\\ b\" "
                        + "\"\\\"\" "
                        + "\"\\\"\\\"\" "
                        + "\"\\\\ \" "
                        + "\" \" "
                        + "\"\t\" "
                        + "\"\" "
                        + "\"C:\\Program Files\\\\\" "
                        + "path\\");
    }
}
