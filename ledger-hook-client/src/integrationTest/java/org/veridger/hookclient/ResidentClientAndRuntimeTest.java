// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * Real loopback and filesystem tests for {@link ResidentRuntime}, {@link ResidentClient}, {@link ClientCommand}, and
 * {@link HookClient}.
 */
@VeridgerKind("INT")
class ResidentClientAndRuntimeTest {

    private @Nullable HttpServer server;

    @AfterEach
    void tearDown() {
        HttpServer running = server;
        if (running != null) {
            running.stop(0);
            server = null;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9510")
    @Test
    @DisplayName("HCL-RT-01 ResidentRuntime installs resident jar once per build and prunes stale builds")
    void residentRuntimeInstallAndPrune(@TempDir Path home) throws IOException {
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(home,
                org.veridger.files.ProcessAccount.name().orElse(""));
        ResidentRuntime runtime = new ResidentRuntime(home, files, Ticker.SYSTEM);
        assertThat(runtime.pruneOtherBuilds("build-a")).isZero();

        Path sourceDir = home.resolve("plugin");
        Files.createDirectories(sourceDir);
        Path jarFile = sourceDir.resolve(ResidentJar.FILE_NAME);
        Files.writeString(jarFile, "fake-jar-bytes-v1", StandardCharsets.UTF_8);
        ResidentJar jarA = new ResidentJar(jarFile, "build-a");

        Path installedFirst = runtime.install(jarA);
        assertThat(installedFirst).isRegularFile();
        assertThat(runtime.install(jarA)).isEqualTo(installedFirst);

        ResidentJar jarB = new ResidentJar(jarFile, "build-b");
        Path installedB = runtime.install(jarB);
        assertThat(installedB).isRegularFile();

        assertThat(runtime.pruneOtherBuilds("build-b")).isZero();
        assertThat(installedFirst.getParent()).doesNotExist();
        assertThat(installedB).isRegularFile();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9511")
    @Test
    @DisplayName("HCL-RC-01 / WCL-10 ResidentClient round-trips /call and /stop, maps 401/500/malformed/connect/timeout errors; the timeout is the one of a program that never answers, and the calls that are answered wait as long as a host call allows")
    void residentClientLoopbackAndFailurePaths() throws IOException, ResidentException {
        Wire wire = new Wire();
        String secret = ResidentAddress.newSecret();
        String expectedAuth = "Basic " + Base64.getEncoder()
                .encodeToString(("hook:" + secret).getBytes(StandardCharsets.UTF_8));
        AtomicInteger mode = new AtomicInteger(200);
        AtomicBoolean stopped = new AtomicBoolean(false);
        CountDownLatch answerLate = new CountDownLatch(1);

        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }), 0), 0);
        server = http;
        http.createContext("/call", exchange -> {
            try (exchange) {
                String auth = exchange.getRequestHeaders().getFirst("Authorization");
                if (!expectedAuth.equals(auth)) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                int current = mode.get();
                if (current == 500) {
                    exchange.sendResponseHeaders(500, -1);
                    return;
                }
                if (current == 999) {
                    byte[] junk = "not-wire".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, junk.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(junk);
                    }
                    return;
                }
                if (current == 408) {
                    // no answer until the test has seen the call time out: the wait of the client ends by its timeout alone
                    try {
                        answerLate.await();
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    exchange.sendResponseHeaders(200, -1);
                    return;
                }
                HookCall received = wire.decodeCall(exchange.getRequestBody());
                HookAnswer answer = new HookAnswer(0,
                        ("echo:" + String.join(",", received.arguments())).getBytes(StandardCharsets.UTF_8),
                        "warn".getBytes(StandardCharsets.UTF_8));
                byte[] body = wire.encode(answer);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        http.createContext("/stop", exchange -> {
            try (exchange) {
                stopped.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
        });
        http.start();

        int port = http.getAddress().getPort();
        ResidentAddress okAddress = new ResidentAddress(port, 1L, 2L, "b1", secret);
        ResidentClient client = new ResidentClient(wire, HookClient.ANSWER_TIMEOUT_MILLIS, _ -> true);

        HookAnswer answer = client.call(okAddress, new HookCall(List.of("claude"), "{}".getBytes(StandardCharsets.UTF_8)));
        assertThat(answer.exit()).isZero();
        assertThat(answer.stdout()).asString(StandardCharsets.UTF_8).isEqualTo("echo:claude");
        assertThat(answer.stderr()).asString(StandardCharsets.UTF_8).isEqualTo("warn");

        client.stop(okAddress);
        assertThat(stopped).isTrue();

        ResidentAddress badSecret = new ResidentAddress(port, 1L, 2L, "b1", "wrong-secret");
        assertThatThrownBy(() -> client.call(badSecret, new HookCall(List.of("claude"), new byte[0])))
                .isInstanceOf(ResidentUnreachableException.class);

        mode.set(500);
        assertThatThrownBy(() -> client.call(okAddress, new HookCall(List.of("claude"), new byte[0])))
                .isInstanceOf(ResidentException.class).hasMessageContaining("500");

        mode.set(999);
        assertThatThrownBy(() -> client.call(okAddress, new HookCall(List.of("claude"), new byte[0])))
                .isInstanceOf(ResidentException.class).hasMessageContaining("not understood");

        mode.set(408);
        ResidentClient impatient = new ResidentClient(wire, 250, _ -> true);
        try {
            assertThatThrownBy(() -> impatient.call(okAddress, new HookCall(List.of("claude"), new byte[0])))
                    .isInstanceOf(ResidentException.class).hasMessageContaining("in time");
        } finally {
            answerLate.countDown();
        }

        // bound and not listening: nobody answers at the port, and no other program can take it meanwhile
        try (Socket nobody = new Socket()) {
            nobody.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
            ResidentAddress closedAddress = new ResidentAddress(nobody.getLocalPort(), 1L, 2L, "b1", secret);
            assertThatThrownBy(() -> client.call(closedAddress, new HookCall(List.of("claude"), new byte[0])))
                    .isInstanceOf(ResidentUnreachableException.class);
        }
    }

    /** Writes {@code count} zero bytes in pieces, so that a large answer is sent without being held in memory at once. */
    private static void writeZeros(OutputStream out, long count) throws IOException {
        byte[] piece = new byte[64 * 1024];
        for (long left = count; left > 0; left -= piece.length) {
            out.write(piece, 0, (int) Math.min(piece.length, left));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10039")
    @Test
    @DisplayName("HCL-RC-02 an answer whose standard output is at its limit and whose standard error is not empty is read whole over the loopback; an answer declared one byte over the limit of the answer body, or with a standard output one byte over its limit, is refused as too large, before its content is read")
    void residentClientAnswerLimits() throws IOException, ResidentException {
        String secret = ResidentAddress.newSecret();
        AtomicInteger stdoutLength = new AtomicInteger(Wire.MAX_ANSWER_STREAM_BYTES);
        AtomicBoolean declareOverTheBody = new AtomicBoolean(false);
        // longer than the 64 bytes that the client once read beyond the limit of one output, so the whole answer is above it
        byte[] stderr = "a warning after the largest output\n".repeat(30).getBytes(StandardCharsets.UTF_8);

        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }), 0), 0);
        server = http;
        http.createContext("/call", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (declareOverTheBody.get()) {
                    // the declared length alone is refused: the client reads nothing of the body, so none is written; the
                    // JDK server buffers the headers until the body is flushed, and the close of the short body drops the
                    // connection without a flush, so the headers are flushed here or the client never sees them
                    exchange.sendResponseHeaders(200, Wire.MAX_ANSWER_BODY_BYTES + 1L);
                    exchange.getResponseBody().flush();
                    return;
                }
                int length = stdoutLength.get();
                long body = Integer.BYTES + Integer.BYTES + (long) length + Integer.BYTES + stderr.length;
                exchange.sendResponseHeaders(200, body);
                try (java.io.DataOutputStream out = new java.io.DataOutputStream(exchange.getResponseBody())) {
                    out.writeInt(0);
                    out.writeInt(length);
                    if (length > Wire.MAX_ANSWER_STREAM_BYTES) {
                        // the client refuses the output by its length: the rest of the body is never read (the close of the
                        // short body fails here, and the server drops the connection)
                        out.flush();
                        return;
                    }
                    writeZeros(out, length);
                    out.writeInt(stderr.length);
                    out.write(stderr);
                }
            }
        });
        http.start();
        ResidentAddress address = new ResidentAddress(http.getAddress().getPort(), 1L, 2L, "b1", secret);
        ResidentClient client = new ResidentClient(new Wire(), HookClient.ANSWER_TIMEOUT_MILLIS, _ -> true);
        HookCall call = new HookCall(List.of("codex"), "{}".getBytes(StandardCharsets.UTF_8));

        HookAnswer largest = client.call(address, call);
        assertThat(largest.stdout()).hasSize(Wire.MAX_ANSWER_STREAM_BYTES);
        assertThat(largest.stderr()).isEqualTo(stderr);

        stdoutLength.set(Wire.MAX_ANSWER_STREAM_BYTES + 1);
        assertThatThrownBy(() -> client.call(address, call)).isInstanceOf(ResidentException.class)
                .isNotInstanceOf(ResidentUnreachableException.class)
                .hasMessageContaining("larger than the client accepts").hasMessageContaining("standard output")
                .hasCauseInstanceOf(Wire.LimitExceededException.class);

        declareOverTheBody.set(true);
        assertThatThrownBy(() -> client.call(address, call)).isInstanceOf(ResidentException.class)
                .hasMessageContaining("larger than the client accepts")
                .hasMessageContaining(String.valueOf(Wire.MAX_ANSWER_BODY_BYTES + 1L))
                .hasCauseInstanceOf(Wire.LimitExceededException.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9512")
    @Test
    @DisplayName("HCL-CC-01 ClientCommand & HookClient forward stdout/stderr/exit, handle start and stop, and report closed stdout or unavailable resident")
    void clientCommandAndHookClientEndToEnd(@TempDir Path dir) throws IOException {
        Wire wire = new Wire();
        String secret = ResidentAddress.newSecret();
        AtomicBoolean stopped = new AtomicBoolean(false);
        HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }), 0), 0);
        server = http;
        http.createContext("/call", exchange -> {
            try (exchange) {
                HookCall call = wire.decodeCall(exchange.getRequestBody());
                byte[] body = wire.encode(new HookAnswer(call.arguments().size() == 1 ? 0 : 3,
                        ("words " + call.arguments()).getBytes(StandardCharsets.UTF_8), "ok-err".getBytes(StandardCharsets.UTF_8)));
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        });
        http.createContext("/stop", exchange -> {
            try (exchange) {
                stopped.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
        });
        http.start();

        Path stateDir = dir.resolve("state");
        OwnerOnlyFiles files = OwnerOnlyFiles.forFolder(stateDir,
                org.veridger.files.ProcessAccount.name().orElse(""));
        files.createDirectories(stateDir);
        AddressFile addressFile = AddressFile.of(stateDir.resolve("resident.address"));
        ResidentProcess processes = new ResidentProcess();
        long pid = ProcessHandle.current().pid();
        addressFile.write(new ResidentAddress(http.getAddress().getPort(), pid, processes.startOfCurrent(), "build-1", secret),
                files);

        ResidentFinder finder = new ResidentFinder(addressFile, processes, false);
        // the budget of the calls is on the clock of the test, which stands still: the answers are judged by what they are,
        // never by how long a loaded machine takes to give them (the answer wait keeps the bound of the product)
        FakeTicker ticker = new FakeTicker();
        ResidentClient client = new ResidentClient(wire, HookClient.ANSWER_TIMEOUT_MILLIS, finder);
        ResidentJar jar = new ResidentJar(dir.resolve(ResidentJar.FILE_NAME), "build-1");
        Path home = dir.resolve("home").toAbsolutePath();
        ClientEnvironment environment = new ClientEnvironment(home.toString(), null, null, Path.of("java"), dir, dir.resolve("client.jar"));
        // the resident program answers, so the launcher is never asked to start one: a start fails the test
        ResidentLauncher launcher = new ResidentLauncher(StateFolder.locate(home.toString(), null), environment, jar, finder, client,
                new ResidentEnd(processes, ResidentLauncher.GONE_WAIT_MILLIS, ticker), addressFile, ticker, _ -> {
                    throw new AssertionError("the hook client started a resident program while one answers");
                });
        HookClient hookClient = new HookClient(jar, finder, client, launcher, HookClient.CALL_BUDGET_MILLIS, ticker);

        ClientCommand command = new ClientCommand(hookClient, AgentProgram.of(environment), 1024, ticker::nanoTime);
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int exit = command.run(new String[] { "claude", "some", "words" },
                new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                new PrintStream(stdout, true, StandardCharsets.UTF_8),
                new PrintStream(stderr, true, StandardCharsets.UTF_8));
        assertThat(exit).as("the exit code is the one of the program").isEqualTo(3);
        assertThat(stdout.toByteArray()).asString(StandardCharsets.UTF_8).isEqualTo("words [claude, some, words]");
        assertThat(stderr.toByteArray()).asString(StandardCharsets.UTF_8).isEqualTo("ok-err");

        // start with a program of this build that runs: nothing is started (this client has no launcher), exit 0, no output
        ByteArrayOutputStream startOut = new ByteArrayOutputStream();
        ByteArrayOutputStream startErr = new ByteArrayOutputStream();
        int started = command.run(new String[] { "start" }, new ByteArrayInputStream(new byte[0]),
                new PrintStream(startOut, true, StandardCharsets.UTF_8), new PrintStream(startErr, true, StandardCharsets.UTF_8));
        assertThat(started).isZero();
        assertThat(startOut.toByteArray()).isEmpty();
        assertThat(startErr.toByteArray()).isEmpty();

        // Failing stdout triggers OUTPUT_FAILED and exit 2
        ByteArrayOutputStream errOnBrokenOut = new ByteArrayOutputStream();
        PrintStream brokenOut = new PrintStream(new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("broken pipe");
            }
        }, true, StandardCharsets.UTF_8);
        int brokenExit = command.run(new String[] { "claude" },
                new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                brokenOut, new PrintStream(errOnBrokenOut, true, StandardCharsets.UTF_8));
        assertThat(brokenExit).isEqualTo(2);
        assertThat(errOnBrokenOut.toByteArray()).asString(StandardCharsets.UTF_8).contains("could not write");

        // stop command when nothing is running returns 0 cleanly
        addressFile.removeIfOwnedBy(pid);
        int stopNoOp = command.run(new String[] { "stop" }, new ByteArrayInputStream(new byte[0]),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8),
                new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
        assertThat(stopNoOp).isZero();
        assertThat(stopped).isFalse();
    }
}
