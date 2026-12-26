// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** The word {@code connect} as the owner of the PC runs it, and the command that it gives the agents, with the built jars. */
@VeridgerKind("CLI")
@ExtendWith(HookExtension.class)
class ConnectProgramTest {

    private static final String TOKEN = "the-token-of-the-server";
    private static final Pattern PRINTED = Pattern.compile("command: java -jar \"(.+)\" mcp\n");
    private static final String CALL = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}\n";

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1628")
    @Test
    @DisplayName("connect with the built jars prints the command for the agents; the command runs a copy outside the plugin folder, answers an agent, and does so again after the program was ended; the token is neither in what is printed nor in the log of the program, which names a server that is not there")
    void theCommandOfTheAgentsOutlivesTheProgram(HookJar jar) throws Exception {
        try (Socket nobody = new Socket()) {
            // a port that is taken and that nobody listens at
            nobody.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            Run connected = jar.run((TOKEN + "\r\n").getBytes(StandardCharsets.UTF_8), "connect",
                    "http://127.0.0.1:" + nobody.getLocalPort() + "/mcp");
            assertThat(connected.exit()).as(connected.err()).isZero();
            Matcher printed = PRINTED.matcher(connected.out());
            assertThat(printed.matches()).as(connected.out()).isTrue();
            assertThat(connected.err()).isEmpty();
            Path copy = Path.of(printed.group(1));
            assertThat(copy).isEqualTo(jar.home().resolve(".veridger/agent/ledger-client-hook.jar")).hasSameBinaryContentAs(HookJar.JAR);

            HookJar agent = jar.using(copy);
            assertAnswersThatNoServerIsThere(agent);
            assertThat(jar.run(new byte[0], "stop").exit()).isZero();
            assertAnswersThatNoServerIsThere(agent);
        }
        String log = Files.readString(Residents.stateFolders(jar.home()).getFirst().resolve("resident.log"));
        assertThat(log).contains("no answer of the server").doesNotContain(TOKEN);
    }

    private static void assertAnswersThatNoServerIsThere(HookJar agent) throws Exception {
        Run run = agent.run(CALL.getBytes(StandardCharsets.UTF_8), "mcp");
        assertThat(run.exit()).as(run.err()).isZero();
        assertThat(run.out()).startsWith("{").endsWith("}\n").hasLineCount(1).contains("\"id\":1", "SERVER_UNREACHABLE")
                .doesNotContain(TOKEN);
    }
}
