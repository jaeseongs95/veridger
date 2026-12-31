// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.HookBeans;
import org.veridger.hook.resident.command.SignInAccess;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentClient;
import org.veridger.hookclient.ResidentException;
import org.veridger.hookclient.StateFolder;
import org.veridger.hookclient.Wire;
import org.veridger.testing.Waits;

/**
 * Direct loopback tests for {@link SecretFilter}, {@link CallController}, {@link StopController}, and
 * {@link ResidentLife}: the program runs in this JVM the way its process starts it.
 */
@VeridgerKind("INT")
@ResourceLock(HookBeans.LOGGING_OF_THE_JVM)
class ResidentServerLoopbackTest {

    private static final Duration HANGS = Duration.ofSeconds(30);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9464")
    @Test
    @DisplayName("HKS-AUTH-01 SecretFilter admits only the exact user name with the exact secret")
    void secretFilterChecksUserAndSecret() {
        SecretFilter filter;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(ResidentSecret.class, () -> new ResidentSecret("top-secret-value"));
            context.register(SignInAccess.class, SecretFilter.class);
            context.refresh();
            filter = context.getBean(SecretFilter.class);
        }
        for (String wrong : List.of("", "top-secret-valuE", "top-secret-value1", "top-secret-valu", ResidentAddress.newSecret())) {
            assertThat(filter.admits(basic("hook", wrong))).as(wrong).isFalse();
        }
        assertThat(filter.admits(basic("hook", "top-secret-value"))).isTrue();
        assertThat(filter.admits(basic("other", "top-secret-value"))).isFalse();
        assertThat(filter.admits("Bearer top-secret-value")).isFalse();
        assertThat(filter.admits(null)).isFalse();
    }

    private static String basic(String user, String secret) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9465")
    @Test
    @DisplayName("HKS-SRV-01 the resident program enforces auth on /call and /stop, 411/413/400/200 on /call, lock exclusivity, and clean /stop, and listens on the loopback only")
    void residentServerHandlesAllHttpBranchesAndCleanShutdown(@TempDir Path home) throws Exception {
        StateFolder state = StateFolder.locate(home.toString(), home.resolve("keys").toString());
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> running = pool.submit(() -> start(state, "build-test"));

            try {
                AddressFile addressFile = AddressFile.of(state.addressFile());
                ResidentAddress address = waitForAddress(addressFile, running::isDone);
                assertThat(address.build()).isEqualTo("build-test");

                // A second program on the same state folder ends at once because the first holds the InstanceLock
                assertThat(start(state, "build-second")).isZero();
                assertThat(addressFile.read()).contains(address);

                // Valid /call (empty args -> HookCli prints usage and returns exit 2)
                ResidentClient client = new ResidentClient(new Wire(), (int) HANGS.toMillis(), _ -> true);
                HookAnswer answer = client.call(address, new HookCall(List.of(), new byte[0]));
                assertThat(answer.exit()).isEqualTo(2);
                assertThat(answer.stderr()).asString(StandardCharsets.UTF_8).contains("usage:");

                String authHeader = "Basic " + Base64.getEncoder()
                        .encodeToString(("hook:" + address.secret()).getBytes(StandardCharsets.UTF_8));

                // 400 Bad Request on malformed Wire body
                assertThat(statusOf(address.port(), "/call", authHeader, new byte[] { 1, 2, 3 })).isEqualTo(400);

                // 411 Length Required (chunked without Content-Length) & 413 Payload Too Large over raw loopback socket
                String chunkedReply = sendRaw(address.port(), "POST /call HTTP/1.1\r\nHost: 127.0.0.1:" + address.port()
                        + "\r\nAuthorization: " + authHeader
                        + "\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n0\r\n\r\n");
                assertThat(chunkedReply).startsWith("HTTP/1.1 411 ");

                String hugeReply = sendRaw(address.port(), "POST /call HTTP/1.1\r\nHost: 127.0.0.1:" + address.port()
                        + "\r\nAuthorization: " + authHeader
                        + "\r\nContent-Length: 999999999\r\nConnection: close\r\n\r\n");
                assertThat(hugeReply).startsWith("HTTP/1.1 413 ");

                // 401 Unauthorized without secret
                assertThat(statusOf(address.port(), "/call", null, new byte[0])).isEqualTo(401);
                assertThat(statusOf(address.port(), "/stop", null, new byte[0])).isEqualTo(401);
                assertThat(running).as("the refused /stop did not stop it").isNotDone();

                // the refusal reaches a client that still sends the largest input
                ResidentAddress unknown = new ResidentAddress(address.port(), address.pid(), address.processStart(), address.build(),
                        ResidentAddress.newSecret());
                assertThatThrownBy(() -> client.call(unknown, new HookCall(List.of(), new byte[Wire.MAX_STDIN_BYTES])))
                        .isInstanceOf(ResidentException.class).hasMessageContaining("does not know this client");

                assertListensOnTheLoopbackOnly(address.port());

                // Clean shutdown via /stop removes the address file
                client.stop(address);
                assertThat(running.get(HANGS.toSeconds(), TimeUnit.SECONDS)).isZero();
                assertThat(state.addressFile()).doesNotExist();
            } finally {
                running.cancel(true);
                pool.shutdownNow();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9802")
    @Test
    @DisplayName("HKS-SRV-02 the resident program stops listening when the address file cannot be removed and reports that failure")
    void residentServerStopsWhenTheAddressCannotBeRemoved(@TempDir Path home) throws Exception {
        StateFolder state = StateFolder.locate(home.toString(), home.resolve("keys").toString());
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Integer> running = pool.submit(() -> start(state, "build-test"));
            try {
                ResidentAddress address = waitForAddress(AddressFile.of(state.addressFile()), running::isDone);
                // a folder in the place of the address file cannot be read, so the removal at the end fails
                Files.delete(state.addressFile());
                Files.createDirectory(state.addressFile());

                new ResidentClient(new Wire(), (int) HANGS.toMillis(), _ -> true).stop(address);

                assertThat(running.get(HANGS.toSeconds(), TimeUnit.SECONDS)).as("the exit code tells the failure").isEqualTo(2);
                assertThatThrownBy(() -> new Socket("127.0.0.1", address.port()).close())
                        .isInstanceOf(ConnectException.class);
            } finally {
                running.cancel(true);
                pool.shutdownNow();
            }
        }
    }

    /** Runs the program in this thread until it ends, and returns its exit code. */
    private static int start(StateFolder state, String build) {
        return HookBeans.runProgram("start", state.directory().toString(), build);
    }

    /**
     * The address of a resident that starts in another thread. A start that fails ends the wait at once; the time only bounds a
     * resident that hangs, so it is far above what a start takes on a busy machine.
     */
    private static ResidentAddress waitForAddress(AddressFile file, BooleanSupplier ended)
            throws IOException, InterruptedException {
        Waits.untilOrFail("the resident address file", HANGS, () -> ended.getAsBoolean() || file.read().isPresent());
        return file.read().orElseThrow(() -> new AssertionError("the resident ended without an address"));
    }

    /** The status of a request to the resident server. */
    private static int statusOf(int port, String path, @Nullable String auth, byte[] body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + path).toURL().openConnection();
        try {
            conn.setRequestMethod("POST");
            if (auth != null) {
                conn.setRequestProperty("Authorization", auth);
            }
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(body);
            }
            return conn.getResponseCode();
        } finally {
            conn.disconnect();
        }
    }

    /** A connection to the port on any other address of this machine is refused (one with none has nothing to refuse). */
    private static void assertListensOnTheLoopbackOnly(int port) throws IOException {
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            for (InetAddress other : Collections.list(network.getInetAddresses())) {
                if (other instanceof Inet4Address && !other.isLoopbackAddress()) {
                    assertThatThrownBy(() -> new Socket(other, port).close()).as("%s", other).isInstanceOf(ConnectException.class);
                }
            }
        }
    }

    private static String sendRaw(int port, String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout((int) HANGS.toMillis());
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.UTF_8));
            out.flush();
            try (java.io.BufferedReader reader = new java.io.BufferedReader(
                    new java.io.InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                return line == null ? "" : line;
            }
        }
    }
}
