// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.BroadAccess;

/** SEC-SYS-09: light hook client enforces a bounded stdin cap and exits with code 2 before calling the resident. */
@VeridgerKind("UNIT")
class ClientCommandStdinLimitTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7249")
    @Test
    @DisplayName("SEC-SYS-09: oversized stdin exits with code 2 without invoking the resident hook")
    void oversizedStdinFailsClosedWithExit2(@TempDir Path dir) throws IOException {
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        ClientCommand command = new ClientCommand(setup.hook(), AgentProgram.of(setup.environment()), 64, System::nanoTime);
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exit = command.run(new String[] {"codex"},
                new ByteArrayInputStream(new byte[65]),
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));

        assertThat(exit).isEqualTo(2);
        assertThat(stdout.size()).isZero();
        assertThat(stderr.toString(StandardCharsets.UTF_8)).contains("hook I/O failure");
        assertThat(setup.state().directory()).as("a call that reaches the client makes the state folder").doesNotExist();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-8151")
    @Test
    @DisplayName("a line for a person is written in the encoding of the stream that the client was given, not in UTF-8 whatever it is")
    void aLineIsInTheEncodingOfItsReader(@TempDir Path dir) throws IOException {
        Path home = Files.createDirectory(dir.resolve("한글"));
        assumeTrue(BroadAccess.supported(home), "another account is kept out by permissions or ACLs");
        ClientSetup setup = ClientSetup.in(home, ClientSetup.placeholderJars(home));
        setup.publish(setup.ownAddress(1));
        BroadAccess.open(setup.state().addressFile());
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        new ClientCommand(setup.hook(), AgentProgram.of(setup.environment()), 64, System::nanoTime).run(new String[] {"codex"},
                new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_16LE),
                new PrintStream(stderr, true, StandardCharsets.UTF_16LE));

        assertThat(stderr.toString(StandardCharsets.UTF_16LE)).startsWith("ledger: ").contains("한글").endsWith("\n");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7955")
    @Test
    @DisplayName("an address file that another account can change is not used: the call ends with exit code 2 and names the file and the "
            + "reason")
    void anAddressFileThatAnotherAccountCanChangeIsNotUsed(@TempDir Path dir) throws IOException {
        assumeTrue(BroadAccess.supported(dir), "another account is kept out by permissions or ACLs");
        ClientSetup setup = ClientSetup.in(dir, ClientSetup.placeholderJars(dir));
        setup.publish(setup.ownAddress(1));
        BroadAccess.open(setup.state().addressFile());
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int exit = new ClientCommand(setup.hook(), AgentProgram.of(setup.environment()), 64, System::nanoTime).run(new String[] {"codex"},
                new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)), new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));

        assertThat(exit).isEqualTo(2);
        assertThat(stdout.size()).isZero();
        assertThat(stderr.toString(StandardCharsets.UTF_8)).isEqualTo("ledger: the hook program is not available: "
                + setup.state().addressFile() + ": another account can change it\n");
    }
}
