// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
}
