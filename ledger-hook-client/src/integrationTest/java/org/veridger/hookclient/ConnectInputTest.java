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
    @DisplayName("the client hands the standard input of connect on to the resident program, and then prints the command for the agents, whose copy it has made; when the program refuses, there is no command and no copy")
    void theInputOfConnectReachesTheProgram(@TempDir Path dir) throws IOException {
        // the program of the rig answers a call with its input
        try (TimingRig rig = new TimingRig(dir)) {
            rig.publish(rig.newPid());
            ClientCommand command = new ClientCommand(rig.hook(), rig.agentProgram, Wire.MAX_STDIN_BYTES, rig.ticker::nanoTime);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            String[] words = {"connect", "https://ledger.example.com/mcp"};

            rig.exit = 2;
            assertThat(run(command, words, out)).isEqualTo(2);
            assertThat(out.toString(StandardCharsets.UTF_8)).as("the answer of the program, which is the input").isEqualTo("the token\n");
            assertThat(rig.agentProgram.jar()).doesNotExist();

            rig.exit = 0;
            out.reset();
            assertThat(run(command, words, out)).isZero();
            assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("command: java -jar \"" + rig.agentProgram.jar() + "\" mcp\n");
            assertThat(rig.agentProgram.jar()).isRegularFile();
        }
    }

    private static int run(ClientCommand command, String[] words, ByteArrayOutputStream out) {
        return command.run(words, new ByteArrayInputStream("the token\n".getBytes(StandardCharsets.UTF_8)),
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10250")
    @ParameterizedTest
    @ValueSource(strings = {"connect --help", "connect https://ledger.example.com/mcp --help",
            "connect https://ledger.example.com/mcp more"})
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

            new ClientCommand(rig.hook(), rig.agentProgram, Wire.MAX_STDIN_BYTES, rig.ticker::nanoTime).run(line.split(" "), terminal,
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                    new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));

            assertThat(rig.answered).as("the program was asked").hasValue(1);
        }
    }
}
