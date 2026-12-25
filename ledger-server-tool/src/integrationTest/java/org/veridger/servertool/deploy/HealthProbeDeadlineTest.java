// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.servertool.deploy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;

/**
 * The time of a health check covers the body of the answer (the bound of 60 s only keeps a defect from hanging the build).
 */
@VeridgerKind("INT")
class HealthProbeDeadlineTest {

    private static final Duration LIMIT = Duration.ofMillis(300);
    private static final Duration HANG = Duration.ofSeconds(60);

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9704")
    @Test
    @DisplayName("a health answer whose body stops flowing is not healthy, and the probe returns")
    void aStalledHealthAnswerIsNotHealthy() throws IOException {
        try (TransferTestServer server = TransferTestServer.start(
                _ -> Reply.stalled("{\"status\":\"UP\"".getBytes(StandardCharsets.UTF_8)));
                SystemHostUpdateHealthProbe probe = probe(LIMIT)) {
            HostUpdateHealthProbe.ProbeResult result = assertTimeoutPreemptively(HANG,
                    () -> probe.probe(URI.create(server.url()).getPort()));
            assertThat(result.up()).isFalse();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9705")
    @Test
    @DisplayName("a health answer whose Content-Length is no length is not healthy, not an unexpected failure")
    void anInvalidHealthAnswerIsNotHealthy() throws IOException {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                SystemHostUpdateHealthProbe probe = probe(HANG)) {
            CompletableFuture<Void> answered = CompletableFuture.runAsync(() -> answerOnce(server));
            HostUpdateHealthProbe.ProbeResult result = assertTimeoutPreemptively(HANG, () -> probe.probe(server.getLocalPort()));
            assertThat(result.up()).isFalse();
            answered.join();
        }
    }

    /** A probe on a client as the product makes it, with this limit for the connection and for the whole answer. */
    private static SystemHostUpdateHealthProbe probe(Duration timeout) {
        HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).proxy(ProxySelector.of(null))
                .connectTimeout(timeout).build();
        return new SystemHostUpdateHealthProbe(client, timeout);
    }

    private static void answerOnce(ServerSocket server) {
        try (Socket socket = server.accept(); OutputStream out = socket.getOutputStream();
                BufferedReader request = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))) {
            assertThat(request.lines().takeWhile(line -> !line.isEmpty()).toList()).first().asString().startsWith("GET /");
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: 99999999999999999999\r\n\r\n{}").getBytes(StandardCharsets.US_ASCII));
        } catch (IOException clientGone) {
            throw new UncheckedIOException(clientGone);
        }
    }
}
