// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.hook.HookBeans;
import org.veridger.hook.HookCli;
import org.veridger.hookclient.AddressFile;
import org.veridger.hookclient.HookAnswer;
import org.veridger.hookclient.HookCall;
import org.veridger.hookclient.ResidentAddress;
import org.veridger.hookclient.ResidentClient;
import org.veridger.hookclient.StateFolder;
import org.veridger.hookclient.Wire;
import org.veridger.testing.Waits;

/**
 * Direct loopback tests for {@link SecretAuthenticator}, {@link CallHandler}, {@link StopHandler}, and
 * {@link ResidentServer}.
 */
@VeridgerKind("INT")
class ResidentServerLoopbackTest {

    private static final Duration HANGS = Duration.ofSeconds(30);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9464")
    @Test
    @DisplayName("HKS-AUTH-01 SecretAuthenticator enforces exact username and constant-time secret comparison")
    void secretAuthenticatorChecksUserAndSecret() {
        SecretAuthenticator auth = new SecretAuthenticator("top-secret-value");
        assertThat(auth.getRealm()).isEqualTo("ledger-client-hook");
        assertThat(auth.checkCredentials("hook", "top-secret-value")).isTrue();
        assertThat(auth.checkCredentials("other", "top-secret-value")).isFalse();
        assertThat(auth.checkCredentials("hook", "wrong-secret")).isFalse();
        assertThat(auth.checkCredentials("other", "wrong-secret")).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9465")
    @Test
    @DisplayName("HKS-SRV-01 ResidentServer enforces auth, 405/411/413/400/200 on /call, lock exclusivity, and clean /stop")
    void residentServerHandlesAllHttpBranchesAndCleanShutdown(@TempDir Path home) throws Exception {
        StateFolder state = StateFolder.locate(home.toString(), home.resolve("keys").toString());
        HookCli cli = HookBeans.cli();
        HookService service = new HookService(cli);
        ResidentServer server = new ResidentServer(service,
                new ResidentAccountProperties(""));

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> running = pool.submit(() -> {
                try {
                    server.run(state, "build-test");
                } catch (IOException | InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            try {
                AddressFile addressFile = new AddressFile(state.addressFile());
                ResidentAddress address = waitForAddress(addressFile, running::isDone);
                assertThat(address.build()).isEqualTo("build-test");

                // A second ResidentServer on the same state folder exits immediately because InstanceLock is held
                server.run(state, "build-second");

                // Valid /call (empty args -> HookCli prints usage and returns exit 2)
                ResidentClient client = new ResidentClient(new Wire(), 2000);
                HookAnswer answer = client.call(address, new HookCall(List.of(), new byte[0]));
                assertThat(answer.exit()).isEqualTo(2);
                assertThat(answer.stderr()).asString(StandardCharsets.UTF_8).contains("usage:");

                String authHeader = "Basic " + Base64.getEncoder()
                        .encodeToString(("hook:" + address.secret()).getBytes(StandardCharsets.UTF_8));

                // 405 Method Not Allowed on GET /call
                assertThat(statusOf(address.port(), "GET", authHeader, null)).isEqualTo(405);

                // 400 Bad Request on malformed Wire body
                assertThat(statusOf(address.port(), "POST", authHeader, new byte[] { 1, 2, 3 })).isEqualTo(400);

                // 411 Length Required (chunked without Content-Length) & 413 Payload Too Large over raw loopback socket
                String chunkedReply = sendRaw(address.port(), "POST /call HTTP/1.1\r\nHost: 127.0.0.1:" + address.port()
                        + "\r\nAuthorization: " + authHeader
                        + "\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n0\r\n\r\n");
                assertThat(chunkedReply).startsWith("HTTP/1.1 411 ");

                String hugeReply = sendRaw(address.port(), "POST /call HTTP/1.1\r\nHost: 127.0.0.1:" + address.port()
                        + "\r\nAuthorization: " + authHeader
                        + "\r\nContent-Length: 999999999\r\nConnection: close\r\n\r\n");
                assertThat(hugeReply).startsWith("HTTP/1.1 413 ");

                String nonNumericLen = sendRaw(address.port(), "POST /call HTTP/1.1\r\nHost: 127.0.0.1:" + address.port()
                        + "\r\nAuthorization: " + authHeader
                        + "\r\nContent-Length: abc\r\nConnection: close\r\n\r\n");
                assertThat(nonNumericLen).startsWith("HTTP/1.1 400 ");

                // 401 Unauthorized without secret
                assertThat(statusOf(address.port(), "POST", null, new byte[0])).isEqualTo(401);

                // Clean shutdown via /stop removes the address file
                client.stop(address);
                running.get(HANGS.toSeconds(), TimeUnit.SECONDS);
                assertThat(state.addressFile()).doesNotExist();
            } finally {
                running.cancel(true);
                pool.shutdownNow();
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9802")
    @Test
    @DisplayName("HKS-SRV-02 ResidentServer stops listening when the address file cannot be removed and reports that failure")
    void residentServerStopsWhenTheAddressCannotBeRemoved(@TempDir Path home) throws Exception {
        StateFolder state = StateFolder.locate(home.toString(), home.resolve("keys").toString());
        ResidentServer server = new ResidentServer(new HookService(HookBeans.cli()), new ResidentAccountProperties(""));

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> running = pool.submit(() -> {
                server.run(state, "build-test");
                return null;
            });
            try {
                ResidentAddress address = waitForAddress(new AddressFile(state.addressFile()), running::isDone);
                // a folder in the place of the address file cannot be read, so the removal at the end fails
                Files.delete(state.addressFile());
                Files.createDirectory(state.addressFile());

                new ResidentClient(new Wire(), 2000).stop(address);

                assertThatThrownBy(() -> running.get(HANGS.toSeconds(), TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class)
                        .hasCauseInstanceOf(IOException.class);
                assertThatThrownBy(() -> new Socket("127.0.0.1", address.port()).close())
                        .isInstanceOf(ConnectException.class);
            } finally {
                running.cancel(true);
                pool.shutdownNow();
            }
        }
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

    /** The status of a request to the call endpoint of the resident server. */
    private static int statusOf(int port, String method, @Nullable String auth, byte @Nullable [] body) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/call").toURL().openConnection();
        try {
            conn.setRequestMethod(method);
            if (auth != null) {
                conn.setRequestProperty("Authorization", auth);
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(body);
                }
            }
            return conn.getResponseCode();
        } finally {
            conn.disconnect();
        }
    }

    private static String sendRaw(int port, String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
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
