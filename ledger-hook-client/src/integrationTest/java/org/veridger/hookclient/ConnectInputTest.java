// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The one command of a person that has an input: the token of the server comes to {@code connect} on the standard input. */
@VeridgerKind("INT")
class ConnectInputTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10162")
    @Test
    @DisplayName("the client hands the standard input of connect on to the resident program, with and without the option of the port")
    void theInputOfConnectReachesTheProgram(@TempDir Path dir) throws IOException {
        // the program of the rig answers a call with its input
        try (TimingRig rig = new TimingRig(dir)) {
            rig.publish(rig.newPid());
            ClientCommand command = new ClientCommand(rig.hook(), Wire.MAX_STDIN_BYTES, rig.ticker::nanoTime);
            for (String[] words : new String[][] {{"connect", "https://ledger.example.com/mcp"},
                    {"connect", "https://ledger.example.com/mcp", "--port=20000"}}) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();

                int exit = command.run(words, new ByteArrayInputStream("the token\n".getBytes(StandardCharsets.UTF_8)),
                        new PrintStream(out, true, StandardCharsets.UTF_8),
                        new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

                assertThat(exit).isZero();
                assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("the token\n");
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10250")
    @ParameterizedTest
    @ValueSource(strings = {"connect --help", "connect https://ledger.example.com/mcp --help",
            "connect https://ledger.example.com/mcp --port=20000 more"})
    @DisplayName("a connect that is not in its form goes to the resident program, which says so, without waiting for a token")
    void anotherFormOfConnectWaitsForNoInput(String line, @TempDir Path dir) throws IOException {
        // the input of a terminal does not end by itself, so a read fails here
        InputStream terminal = new InputStream() {
            @Override
            public int read() {
                throw new AssertionError("connect waits for input that is of no use");
            }
        };
        try (TimingRig rig = new TimingRig(dir)) {
            rig.publish(rig.newPid());

            new ClientCommand(rig.hook(), Wire.MAX_STDIN_BYTES, rig.ticker::nanoTime).run(line.split(" "), terminal,
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

            assertThat(rig.answered).as("the program was asked").hasValue(1);
        }
    }
}
