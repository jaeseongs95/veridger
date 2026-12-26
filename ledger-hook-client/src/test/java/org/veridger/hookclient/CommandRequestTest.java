// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The body of a command on its way to the resident program. */
@VeridgerKind("UNIT")
class CommandRequestTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7917")
    @Test
    @DisplayName("the resident program reads the command line, the folder, the language, the variables, the settings and the input as the caller has them, and leaves what a later release has added")
    void theProgramReadsWhatTheCallerHas() throws IOException {
        CommandRequest request = new CommandRequest(List.of("tests-scan", "", "폴더 é"), "/작업/a b", "ko-KR", Map.of("PATH", "/bin", "EMPTY", ""),
                Map.of("ledger.mcp.token", "값"), "header.body.signature\n");
        byte[] body = request.encode();

        CommandRequest read = CommandRequest.decode(new ByteArrayInputStream(Arrays.copyOf(body, body.length + 9)));

        assertThat(read).isEqualTo(request);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8084")
    @ParameterizedTest
    @ValueSource(ints = {-1, Integer.MIN_VALUE})
    @DisplayName("a body with a negative count of words, of variables or of properties, or with a text of a negative length, is no request")
    void aNegativeCountIsRefused(int negative) throws IOException {
        for (int place = 0; place < 4; place++) {
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(body);
            // no words, the folder and the language, no variables, no properties, the input
            int[] numbers = {0, 0, 0, 0, 0, 0};
            numbers[new int[] {0, 1, 3, 4}[place]] = negative;
            for (int number : numbers) {
                out.writeInt(number);
            }

            assertThatThrownBy(() -> CommandRequest.decode(new ByteArrayInputStream(body.toByteArray()))).as("place %d", place)
                    .isInstanceOf(IOException.class).hasMessageContaining("is negative");
        }
    }
}
