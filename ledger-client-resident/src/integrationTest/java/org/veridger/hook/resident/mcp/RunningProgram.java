// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.veridger.hook.HookBeans;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.ClientEnvironment;
import org.veridger.hookclient.CommandClient;
import org.veridger.hookclient.CommandRequest;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentClient;
import org.veridger.hookclient.ResidentException;
import org.veridger.hookclient.StateFolder;
import org.veridger.hookclient.Wire;
import org.veridger.testing.Waits;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The resident program in this JVM, the way its process starts it, and its client. */
final class RunningProgram implements AutoCloseable {

    /** Only bounds a program that hangs: far above what a start, an answer or an end takes on a busy machine. */
    static final Duration HANGS = Duration.ofSeconds(30);

    /** What an agent of the PC has in its settings. */
    record Agent(URI url, String secret) {

        /** A request of the agent, with its secret. */
        HttpRequest.Builder request() {
            return HttpRequest.newBuilder(url).timeout(HANGS).header("Authorization", "Bearer " + secret);
        }
    }

    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final ResidentClient client = new ResidentClient(new Wire(), (int) HANGS.toMillis());
    private final Future<Integer> end;
    private final ResidentAddress address;
    private final StateFolder state;

    private RunningProgram(StateFolder state) throws IOException, InterruptedException {
        this.state = state;
        Path home = home();
        end = pool.submit(() -> HookBeans.runProgram("start", state.directory().toString(), "build-test",
                "--ledger.hook.user-home=" + home, "--ledger.hook.key-dir=" + home.resolve("keys")));
        AddressFile file = AddressFile.of(state.addressFile());
        Waits.untilOrFail("the address of the program", HANGS, () -> end.isDone() || file.read().isPresent());
        address = file.read().orElseThrow(() -> new AssertionError("the program ended without an address"));
    }

    /** The home folder of the test (see state) and not the one of this PC, whose keys no test touches. */
    private Path home() {
        return state.directory().resolve("../../..").normalize();
    }

    /** The state folder of the tests in this home folder. */
    static StateFolder state(Path home) {
        return StateFolder.locate(home.toString(), home.resolve("keys").toString());
    }

    static RunningProgram start(StateFolder state) throws IOException, InterruptedException {
        return new RunningProgram(state);
    }

    /** Where the hook calls go, with their secret. */
    ResidentAddress address() {
        return address;
    }

    /** The answer of the program to these words, asked by its client. */
    HookAnswer call(String stdin, String... words) {
        try {
            return client.call(address, new HookCall(List.of(words), stdin.getBytes(StandardCharsets.UTF_8)));
        } catch (ResidentException failure) {
            throw new AssertionError("the program did not answer", failure);
        }
    }

    /** The arguments of a call as the hook of the program gives them to the host of this session, with its attestation. */
    JsonNode signed(String session, String tool, Map<String, Object> arguments) {
        JsonMapper mapper = JsonMapper.builder().build();
        HookAnswer answer = call(mapper.writeValueAsString(Map.of("tool_name", "mcp__ledger__" + tool, "tool_input", arguments,
                "session_id", session)), "claude");
        JsonNode signed = mapper.readTree(answer.stdout()).path("hookSpecificOutput").path("updatedInput");
        assertThat(signed.has("_hostAttestation")).as("the hook signed the call").isTrue();
        return signed;
    }

    /** Connects the PC with the server and answers what the command prints for the agents. */
    Agent connect(URI server, String token, String... options) {
        String[] words = options.length == 0 ? new String[] {"connect", server.toString()}
                : new String[] {"connect", server.toString(), options[0]};
        HookAnswer answer = call(token + "\n", words);
        assertThat(answer.stderr()).asString(StandardCharsets.UTF_8).contains("new secret").doesNotContain(token);
        assertThat(answer.exit()).isZero();
        String printed = new String(answer.stdout(), StandardCharsets.UTF_8);
        assertThat(printed).matches("url: http://127\\.0\\.0\\.1:\\d+/mcp\nheader: Authorization: Bearer [\\w-]{43}\n")
                .doesNotContain(token);
        List<String> lines = printed.lines().toList();
        return new Agent(URI.create(lines.getFirst().substring("url: ".length())),
                lines.getLast().substring("header: Authorization: Bearer ".length()));
    }

    /** What {@code mcp-check} says of this server on its standard error, run as {@code ledger-cli} has it run. */
    String check(URI server) {
        ByteArrayOutputStream errors = new ByteArrayOutputStream();
        CommandRequest request = new CommandRequest(List.of("mcp-check", "--url=" + server), state.directory().toString(), "en", Map.of(),
                Map.of("ledger.secrets.directory", state.directory().resolve("none").toString()), "");
        new CommandClient(new ClientEnvironment(home().toString(), null, home().resolve("keys").toString(), Path.of("no-java"),
                state.directory(), Path.of("no-jar"))).run(request, new PrintStream(OutputStream.nullOutputStream(), true,
                StandardCharsets.UTF_8), new PrintStream(errors, true, StandardCharsets.UTF_8));
        return errors.toString(StandardCharsets.UTF_8);
    }

    /** A port of the loopback address that nothing listens on. */
    static int freePort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    @Override
    public void close() {
        try {
            client.stop(address);
            assertThat(end.get(HANGS.toSeconds(), TimeUnit.SECONDS)).as("the exit code of the program").isZero();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while the program ended", interrupted);
        } catch (ResidentException | ExecutionException | TimeoutException failure) {
            throw new AssertionError("the program did not end", failure);
        } finally {
            end.cancel(true);
            pool.shutdownNow();
        }
    }
}
