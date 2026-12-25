// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/** To which program a command goes. The program of the hook is a server in this JVM, and its build is another one than of the jar. */
@VeridgerKind("CLI")
class CommandClientTest {

    private static final CommandRequest REQUEST = new CommandRequest(List.of("tests-convert"), "/work", "en", Map.of(), Map.of(), "");

    @TempDir
    Path directory;

    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();
    private HttpServer hook;
    private ClientSetup setup;
    private ResidentAddress address;

    @BeforeEach
    void theProgramOfTheHookRuns() throws IOException {
        Path clientJar = StubJar.create(directory, CommandStub.class);
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(clientJar))) {
            jar.putNextEntry(new JarEntry(ResidentJar.FILE_NAME));
            Files.copy(directory.resolve(ResidentJar.FILE_NAME), jar);
        }
        setup = ClientSetup.in(directory, clientJar);
        hook = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        hook.start();
        address = new ResidentAddress(hook.getAddress().getPort(), ProcessHandle.current().pid(), setup.processes().startOfCurrent(),
                "another-build", ClientSetup.SECRET);
        setup.publish(address);
    }

    @AfterEach
    void endThePrograms() throws Exception {
        hook.stop(0);
        for (ResidentAddress left : beside().read().stream().toList()) {
            List<ProcessHandle> running = ProcessHandle.of(left.pid()).stream().toList();
            setup.processes().destroy(left);
            for (ProcessHandle process : running) {
                awaitClosedFiles(process);
            }
        }
    }

    /** On Windows a program that ends is no longer alive before its files are closed, and the folder of the test is deleted then. */
    private static void awaitClosedFiles(ProcessHandle process) throws Exception {
        process.onExit().get(1, TimeUnit.MINUTES);
    }

    /** The address file of the program that runs the commands beside the one of the hook. */
    private AddressFile beside() {
        return new AddressFile(setup.state().ofCommands().addressFile());
    }

    private int run() {
        return new CommandClient(setup.environment()).run(REQUEST, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    /** The program of the hook answers a command with one line and, if it ends it, exit code 3. */
    private void takesCommands(boolean ended) {
        hook.createContext("/command", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, 0);
                CommandAnswer answer = new CommandAnswer(exchange.getResponseBody());
                answer.out("from the program of the hook");
                if (ended) {
                    answer.exit(3);
                }
            }
        });
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1636")
    @Test
    @DisplayName("a command goes to the program that runs, also when it is of another build, and an answer that ends without an exit code is a failure: the lines that came are printed, the reason is on the standard error and the exit code is 1")
    void anAnswerWithoutAnExitCodeIsAFailure() throws IOException {
        takesCommands(false);

        int exit = run();

        assertThat(exit).isEqualTo(1);
        assertThat(out).hasToString("from the program of the hook" + System.lineSeparator());
        assertThat(err.toString(StandardCharsets.UTF_8)).startsWith("ledger: the command could not be carried out: ");
        assertThat(setup.addressFile().read()).as("the program of the hook is not replaced").contains(address);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-CLI-1637")
    @Test
    @DisplayName("where the program of the hook is of a release that takes no commands, the one of the jar runs them beside it; once the program of the hook takes commands, they go there and the other one is ended")
    void theCommandsMoveBackToTheProgramOfTheHook() throws Exception {
        assertThat(run()).as("%s", err).isEqualTo(7);
        assertThat(out).hasToString("from the program of the jar" + System.lineSeparator());
        assertThat(setup.addressFile().read()).as("the program of the hook is not replaced").contains(address);
        ResidentAddress other = beside().read().orElseThrow();
        ProcessHandle process = ProcessHandle.of(other.pid()).orElseThrow();

        takesCommands(true);
        out.reset();

        assertThat(run()).isEqualTo(3);
        assertThat(out).hasToString("from the program of the hook" + System.lineSeparator());
        assertThat(err.toString(StandardCharsets.UTF_8)).isEmpty();
        setup.launcher().awaitGone(other);
        assertThat(setup.processes().isLive(other)).isFalse();
        awaitClosedFiles(process);
    }

    /** A resident program that answers every command with one line and exit code 7. Its jar holds the JDK alone beside it. */
    public static final class CommandStub {

        static void main(String[] args) throws IOException {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/command", CommandStub::answer);
            server.createContext("/stop", exchange -> {
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
                Runtime.getRuntime().halt(0);
            });
            server.start();
            StubJar.Program.publish(Path.of(args[1]), Integer.toString(server.getAddress().getPort()), args[2]);
        }

        private static void answer(HttpExchange exchange) throws IOException {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                byte[] line = "from the program of the jar".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, 0);
                try (java.io.DataOutputStream body = new java.io.DataOutputStream(exchange.getResponseBody())) {
                    body.writeByte(1);
                    body.writeInt(line.length);
                    body.write(line);
                    body.writeByte(3);
                    body.writeInt(7);
                }
            }
        }
    }
}
