// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.files;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** What another program wrote is read as UTF-8 when it is, else in the encoding of the system. */
@VeridgerKind("UNIT")
class ProgramOutputTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7959")
    @Test
    @DisplayName("bytes that are UTF-8 are read as UTF-8")
    void utf8IsReadAsUtf8() {
        assertThat(ProgramOutput.text("done: 완료 é".getBytes(StandardCharsets.UTF_8))).isEqualTo("done: 완료 é");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7960")
    @Test
    @DisplayName("UTF-8 that was cut within a character is still read as UTF-8, up to that character")
    void utf8CutWithinACharacterIsReadUpToIt() {
        byte[] whole = "완료".getBytes(StandardCharsets.UTF_8);

        assertThat(ProgramOutput.text(Arrays.copyOf(whole, whole.length - 1))).isEqualTo("완");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7961")
    @Test
    @DisplayName("bytes that are no UTF-8 are read in the encoding of the system")
    void otherBytesAreReadInTheEncodingOfTheSystem() {
        byte[] korean = {'o', 'k', ' ', (byte) 0xBF, (byte) 0xCF, (byte) 0xB7, (byte) 0xE1};

        assertThat(ProgramOutput.text(korean)).isEqualTo(new String(korean, Charset.forName(System.getProperty("native.encoding"))));
    }
}
