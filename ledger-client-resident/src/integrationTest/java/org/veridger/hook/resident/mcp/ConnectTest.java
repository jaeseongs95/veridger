// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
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

/** The word {@code connect}: what it saves and changes, and what it refuses. */
@VeridgerKind("INT")
@ResourceLock(HookBeans.LOGGING_OF_THE_JVM)
class ConnectTest {

    private final HttpClient http = HttpClient.newHttpClient();
    @AutoClose
    private final FakeServer server = new FakeServer();
    private final StateFolder state;

    @AfterEach
    void endTheClientOfTheTest() {
        http.shutdownNow();
    }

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
    @DisplayName("connect saves the connection in a file of the owner alone, and a later connect takes effect at once: the next call goes to the new server with the new token, and the agents change nothing")
    void aLaterConnectTakesEffectAtOnce() throws Exception {
        try (RunningProgram program = RunningProgram.start(state)) {
            Agent agent = program.connect(server.address("/first"), "token-1");
            assertThat(callOf(agent).path()).isEqualTo("/first");
            assertThat(BroadAccess.ownerOnly(state.connectionFile())).isTrue();

            program.connect(server.address("/second"), "token-2");

            FakeServer.Received call = callOf(agent);
            assertThat(call.path()).isEqualTo("/second");
            assertThat(call.headers()).containsEntry("Authorization", "Bearer token-2");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10275")
    @Test
    @DisplayName("before connect a call of an agent is answered with NOT_CONNECTED and the command that the owner has to run")
    void aPcWithoutAServerSaysSo() throws Exception {
        try (RunningProgram program = RunningProgram.start(state)) {
            String answer = http.send(program.agent().request().POST(BodyPublishers.ofString(
                    "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\"}")).build(), BodyHandlers.ofString()).body();

            assertThat(answer).contains("\"id\":1", "NOT_CONNECTED: ", "the command connect");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10187")
    @Test
    @DisplayName("mcp-check presents the token of the connection to the server of the connection only: another server gets no request without a token of its own")
    void theCheckOfTheServerUsesTheSavedToken() throws Exception {
        try (RunningProgram program = RunningProgram.start(state); FakeServer other = new FakeServer()) {
            program.connect(server.address("/mcp"), "token-1");

            assertThat(program.check(server.address("/mcp"))).contains("exception chain");
            assertThat(server.received()).isNotEmpty()
                    .allSatisfy(call -> assertThat(call.headers()).containsEntry("Authorization", "Bearer token-1"));

            assertThat(program.check(other.address("/mcp"))).contains("No bearer token is set");
            assertThat(other.received()).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10178")
    @Test
    @DisplayName("a connection that cannot be saved changes nothing: exit 2, the connection of before goes on")
    void aConnectionThatCannotBeSavedChangesNothing() throws Exception {
        try (RunningProgram program = RunningProgram.start(state)) {
            Agent agent = program.connect(server.address("/first"), "token-1");
            Files.delete(state.connectionFile());
            Files.createDirectories(state.connectionFile().resolve("in-the-way"));

            HookAnswer refused = program.call("token-2", "connect", server.address("/second").toString());

            assertThat(refused.exit()).isEqualTo(2);
            assertThat(text(refused.stderr())).contains("cannot be saved");
            assertThat(callOf(agent).path()).isEqualTo("/first");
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

            callOf(program.connect(server.address("/mcp"), "token-1"));
        }
    }

    static Stream<Arguments> refused() {
        String allowed = "https://ledger.example.com/mcp";
        return Stream.of(
                Arguments.argumentSet("http to another computer", allowed.replace("https:", "http:"), "token", "https"),
                Arguments.argumentSet("no scheme", "ledger.example.com/mcp", "token", "https"),
                Arguments.argumentSet("no address", "https://ledger example", "token", "https"),
                Arguments.argumentSet("a password", "https://user:password@ledger.example.com/mcp", "token", "user name"),
                Arguments.argumentSet("a query", allowed + "?key=password", "token", "query"),
                Arguments.argumentSet("a fragment", allowed + "#password", "token", "fragment"),
                Arguments.argumentSet("no token", allowed, " \r\n", "token"),
                Arguments.argumentSet("two words as the token", allowed, "pass word", "token"),
                Arguments.argumentSet("a token that no header can carry", allowed, "pässword", "token"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10151")
    @ParameterizedTest
    @MethodSource("refused")
    @DisplayName("connect takes an https address, or http on this PC, without user information, query and fragment, and a token of one word: anything else is exit 2 with the reason, which repeats nothing that can be a secret")
    void whatCannotBeAConnectionIsRefused(String address, String token, String reason) {
        HookAnswer answer = HookBeans.service().answer(new HookCall(List.of("connect", address), token.getBytes(StandardCharsets.UTF_8)));

        assertThat(answer.exit()).isEqualTo(2);
        assertThat(answer.stdout()).isEmpty();
        assertThat(text(answer.stderr())).startsWith("ledger: ").contains(reason).doesNotContain("password", "pass word", "pässword");
    }
}
