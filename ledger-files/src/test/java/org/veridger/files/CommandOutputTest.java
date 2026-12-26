// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The encoding of what a command writes where it has no terminal; with a terminal it is the terminal's, which no test has. */
@VeridgerKind("UNIT")
class CommandOutputTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7958")
    @Test
    @DisplayName("without a terminal a command writes UTF-8, whatever the encoding of the standard stream is")
    void withoutATerminalTheOutputIsUtf8() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream standard = new PrintStream(bytes, true, StandardCharsets.UTF_16LE);

        CommandOutput.on(standard, null).print("한글 é");

        assertThat(bytes.toByteArray()).isEqualTo("한글 é".getBytes(StandardCharsets.UTF_8));
    }
}
