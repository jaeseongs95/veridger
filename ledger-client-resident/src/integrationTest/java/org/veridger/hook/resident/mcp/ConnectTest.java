// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AutoClose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.HookBeans;
import org.veridger.hook.resident.mcp.RunningProgram.Agent;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.StateFolder;
import org.veridger.testing.BroadAccess;

/** The word {@code connect}: what it saves and changes, what it refuses, and what happens when the port is taken. */
@VeridgerKind("INT")
@ResourceLock(HookBeans.LOGGING_OF_THE_JVM)
class ConnectTest {

    @AutoClose
    private final HttpClient http = HttpClient.newHttpClient();
    @AutoClose
    private final FakeServer server = new FakeServer();
    private final int port = RunningProgram.freePort();
    private final StateFolder state;

    ConnectTest(@TempDir Path home) {
        state = RunningProgram.state(home);
    }

    /** What the server got from a call of this agent. */
    private FakeServer.Received callOf(Agent agent) throws Exception {
        server.answers((_, _) -> {
        });
        assertThat(statusOf(agent)).isEqualTo(200);
        return server.received().getFirst();
    }

    /** The status that this agent gets for a call. */
    private int statusOf(Agent agent) throws Exception {
        return http.send(agent.request().POST(BodyPublishers.ofString("{}")).build(), BodyHandlers.discarding()).statusCode();
    }

    private static String text(byte[] output) {
        return new String(output, StandardCharsets.UTF_8);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10148")
    @Test
    @DisplayName("connect saves the connection in a file of the owner alone, and a later connect takes effect at once: the new server and token at the same port with a new secret, while the secret of before is refused, and with --port the address moves and the old port is closed")
    void aLaterConnectMakesANewSecret() throws Exception {
        try (RunningProgram program = RunningProgram.start(state)) {
            Agent first = program.connect(server.address("/first"), "token-1", "--port=" + port);
            assertThat(first.url().getPort()).isEqualTo(port);
            assertThat(callOf(first).path()).isEqualTo("/first");
            assertThatThrownBy(() -> new Socket("127.0.0.2", port).close()).as("another address").isInstanceOf(ConnectException.class);
            assertThat(BroadAccess.ownerOnly(state.connectionFile())).isTrue();

            Agent second = program.connect(server.address("/second"), "token-2");
            assertThat(second.url()).isEqualTo(first.url());
            assertThat(statusOf(first)).as("the secret of before").isEqualTo(401);
            FakeServer.Received call = callOf(second);
            assertThat(call.path()).isEqualTo("/second");
            assertThat(call.headers()).containsEntry("Authorization", "Bearer token-2");

            int otherPort = RunningProgram.freePort();
            Agent moved = program.connect(server.address("/second"), "token-2", "--port=" + otherPort);
            assertThat(moved.url().getPort()).isEqualTo(otherPort);
            callOf(moved);
            assertThatThrownBy(() -> new Socket("127.0.0.1", port).close()).as("the old port").isInstanceOf(ConnectException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10187")
    @Test
    @DisplayName("mcp-check presents the token of the connection to the server of the connection only: another server gets no request without a token of its own")
    void theCheckOfTheServerUsesTheSavedToken() throws Exception {
        try (RunningProgram program = RunningProgram.start(state); FakeServer other = new FakeServer()) {
            program.connect(server.address("/mcp"), "token-1", "--port=" + port);

            assertThat(program.check(server.address("/mcp"))).contains("exception chain");
            assertThat(server.received()).isNotEmpty()
                    .allSatisfy(call -> assertThat(call.headers()).containsEntry("Authorization", "Bearer token-1"));

            assertThat(program.check(other.address("/mcp"))).contains("No bearer token is set");
            assertThat(other.received()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10149")
    @Test
    @DisplayName("connect to a port that another program has fails with exit 2 and the port in the reason, and the connection of before goes on, saved and at work")
    void aTakenPortChangesNothing() throws Exception {
        try (RunningProgram program = RunningProgram.start(state);
                ServerSocket other = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Agent agent = program.connect(server.address("/first"), "token-1", "--port=" + port);
            byte[] saved = Files.readAllBytes(state.connectionFile());

            HookAnswer refused = program.call("token-2", "connect", server.address("/second").toString(),
                    "--port=" + other.getLocalPort());

            assertThat(refused.exit()).isEqualTo(2);
            assertThat(refused.stdout()).isEmpty();
            assertThat(text(refused.stderr())).startsWith("ledger: port " + other.getLocalPort() + " ").contains("--port=");
            assertThat(Files.readAllBytes(state.connectionFile())).isEqualTo(saved);
            assertThat(callOf(agent).path()).isEqualTo("/first");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10150")
    @Test
    @DisplayName("a program that finds the port of the saved connection taken answers the hook calls all the same, but has no MCP address at any port and gives the saved connection up: the secret that the agents sent to the port of the other program is never taken again, also after the next connect")
    void aTakenPortAtTheStartLeavesTheHookAlone() throws Exception {
        Agent agent;
        try (RunningProgram program = RunningProgram.start(state)) {
            agent = program.connect(server.address("/mcp"), "token-1", "--port=" + port);
        }
        try (RunningProgram program = startWithThePortTaken()) {
            assertThat(text(program.call("").stderr())).as("the answer of the hook to a call without words").startsWith("usage: ");

            Agent atTheHookPort = new Agent(agent.url().resolve("//127.0.0.1:" + program.address().port() + "/mcp"), agent.secret());
            assertThat(statusOf(atTheHookPort)).isEqualTo(404);
            assertThat(state.connectionFile()).doesNotExist();

            callOf(program.connect(server.address("/mcp"), "token-1", "--port=" + port));
            assertThat(statusOf(agent)).as("the secret of before").isEqualTo(401);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10178")
    @Test
    @DisplayName("a connection that cannot be saved changes nothing: exit 2, the connection of before goes on and the new port is closed")
    void aConnectionThatCannotBeSavedChangesNothing() throws Exception {
        try (RunningProgram program = RunningProgram.start(state)) {
            Agent agent = program.connect(server.address("/first"), "token-1", "--port=" + port);
            Files.delete(state.connectionFile());
            Files.createDirectories(state.connectionFile().resolve("in-the-way"));
            int otherPort = RunningProgram.freePort();

            HookAnswer refused = program.call("token-2", "connect", server.address("/second").toString(), "--port=" + otherPort);

            assertThat(refused.exit()).isEqualTo(2);
            assertThat(text(refused.stderr())).contains("cannot be saved");
            assertThat(callOf(agent).path()).isEqualTo("/first");
            assertThatThrownBy(() -> new Socket("127.0.0.1", otherPort).close()).as("the new port").isInstanceOf(ConnectException.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10179")
    @Test
    @DisplayName("a damaged file of the connection leaves the hook calls alone, and connect makes a new one")
    void aDamagedConnectionLeavesTheHookAlone() throws Exception {
        Files.createDirectories(state.directory());
        Files.writeString(state.connectionFile(), "server=https://ledger.example.com/mcp\n");
        try (RunningProgram program = RunningProgram.start(state)) {
            assertThat(text(program.call("").stderr())).startsWith("usage: ");

            callOf(program.connect(server.address("/mcp"), "token-1", "--port=" + port));
        }
    }

    private RunningProgram startWithThePortTaken() throws Exception {
        try (ServerSocket other = new ServerSocket(port, 1, InetAddress.getByName("127.0.0.1"))) {
            assertThat(other.isBound()).isTrue();
            return RunningProgram.start(state);
        }
    }

    static Stream<Arguments> refused() {
        String allowed = "https://ledger.example.com/mcp";
        return Stream.of(
                Arguments.argumentSet("http to another computer", allowed.replace("https:", "http:"), List.of(), "token", "https"),
                Arguments.argumentSet("no scheme", "ledger.example.com/mcp", List.of(), "token", "https"),
                Arguments.argumentSet("no address", "https://ledger example", List.of(), "token", "https"),
                Arguments.argumentSet("a password", "https://user:password@ledger.example.com/mcp", List.of(), "token", "user name"),
                Arguments.argumentSet("a query", allowed + "?key=password", List.of(), "token", "query"),
                Arguments.argumentSet("a fragment", allowed + "#password", List.of(), "token", "fragment"),
                Arguments.argumentSet("the port 0", allowed, List.of("--port=0"), "token", "port"),
                Arguments.argumentSet("a port that is too high", allowed, List.of("--port=65536"), "token", "port"),
                Arguments.argumentSet("a port that is no number", allowed, List.of("--port=x"), "token", "port"),
                Arguments.argumentSet("another option", allowed, List.of("--token=password"), "token", "port"),
                Arguments.argumentSet("no token", allowed, List.of(), " \r\n", "token"),
                Arguments.argumentSet("two words as the token", allowed, List.of(), "pass word", "token"),
                Arguments.argumentSet("a token that no header can carry", allowed, List.of(), "pässword", "token"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10151")
    @ParameterizedTest
    @MethodSource("refused")
    @DisplayName("connect takes an https address, or http on this PC, without user information, query and fragment, a port from 1 to 65535 and a token of one word: anything else is exit 2 with the reason, which repeats nothing that can be a secret")
    void whatCannotBeAConnectionIsRefused(String address, List<String> options, String token, String reason) {
        List<String> words = Stream.concat(Stream.of("connect", address), options.stream()).toList();

        HookAnswer answer = HookBeans.service().answer(new HookCall(words, token.getBytes(StandardCharsets.UTF_8)));

        assertThat(answer.exit()).isEqualTo(2);
        assertThat(answer.stdout()).isEmpty();
        assertThat(text(answer.stderr())).startsWith("ledger: ").contains(reason).doesNotContain("password", "pass word", "pässword");
    }
}
