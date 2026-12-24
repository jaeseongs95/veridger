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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7288")
    @Test
    @DisplayName("Windows command line formatter quotes whitespace, empty strings, embedded quotes and trailing backslashes")
    void formatsCommandLineAccordingToWindowsRules() {
        assertThat(WindowsCommandLine.of(List.of("java", "-jar", "resident.jar")))
                .isEqualTo("java -jar resident.jar");
        assertThat(WindowsCommandLine.of(List.of(
                "C:\\Program Files\\Java\\bin\\java.exe",
                "-Dnote=two\twords",
                "",
                "a\"b",
                "C:\\Program Files\\",
                "x\\\"y")))
                .isEqualTo("\"C:\\Program Files\\Java\\bin\\java.exe\" \"-Dnote=two\twords\" \"\" \"a\\\"b\" "
                        + "\"C:\\Program Files\\\\\" \"x\\\\\\\"y\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7289")
    @Test
    @DisplayName("a word without whitespace or quote is not quoted, even with a trailing backslash; a word that needs quotes gets its spaces, quotes and trailing backslashes escaped")
    void quotesOnlyTheWordsThatNeedIt() {
        assertThat(WindowsCommandLine.of(List.of("simple", "with space", "a\"b", "path\\", "trail\\\"")))
                .isEqualTo("simple \"with space\" \"a\\\"b\" path\\ \"trail\\\\\\\"\"");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7290")
    @Test
    @DisplayName("Windows command line formatter refuses empty and NUL-bearing arguments")
    void refusesInvalidCommandArguments() {
        assertThatThrownBy(() -> WindowsCommandLine.of(List.of()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("empty");
        assertThatThrownBy(() -> WindowsCommandLine.of(List.of("ok", "bad\0arg")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("NUL");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7291")
    @Test
    @DisplayName("Command line formatter handles unquoted backslashes, consecutive backslashes before quotes, quote-only args, and whitespace boundaries")
    void formatsComplexWindowsQuotingEdges() {
        assertThat(WindowsCommandLine.of(List.of(
                "C:\\Windows\\System32\\cmd.exe",
                "a\\\\\"b",
                "a\\\\ b",
                "\"",
                "\"\"",
                "\\\\ ",
                " ",
                "\t")))
                .isEqualTo("C:\\Windows\\System32\\cmd.exe "
                        + "\"a\\\\\\\\\\\"b\" "
                        + "\"a\\\\ b\" "
                        + "\"\\\"\" "
                        + "\"\\\"\\\"\" "
                        + "\"\\\\ \" "
                        + "\" \" "
                        + "\"\t\"");
        assertThatThrownBy(() -> WindowsCommandLine.of(List.of("\0leading")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("NUL");
    }
}
