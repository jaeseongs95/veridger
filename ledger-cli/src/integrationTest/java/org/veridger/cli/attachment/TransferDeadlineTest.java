// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.deploy.HostUpdateHealthProbe;
import org.veridger.cli.deploy.SystemHostUpdateHealthProbe;
import org.veridger.cli.support.TransferTestServer;
import org.veridger.cli.support.TransferTestServer.Reply;
import tools.jackson.databind.json.JsonMapper;

/**
 * The time of a call covers the body of its answer. The servers of this test send the head of an answer and then go silent
 * until the test ends, so a call that limited the head alone would never return (the bound of 60 s only keeps such a defect
 * from hanging the build).
 */
@VeridgerKind("INT")
class TransferDeadlineTest {

    private static final Duration LIMIT = Duration.ofMillis(300);
    private static final Duration HANG = Duration.ofSeconds(60);

    private final TransferHttp transfer = new TransferHttp(JsonMapper.builder().build());

    private void call(String url) {
        URI base = URI.create(url);
        try (HttpClient client = TransferHttp.client()) {
            HttpRequest request = TransferHttp.request(base).timeout(LIMIT).GET().build();
            transfer.answer(base, transfer.send(client, request, base), Object.class);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9702")
    @Test
    @DisplayName("a success whose body stops flowing is a failed transfer once the time of the call is over")
    void aStalledSuccessFailsInTime() throws IOException {
        try (TransferTestServer server = TransferTestServer.start(
                _ -> Reply.stalled("{\"a\":".getBytes(StandardCharsets.UTF_8)))) {
            assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> call(server.url()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(failure.getCause()).isInstanceOf(IOException.class);
                    }));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9703")
    @Test
    @DisplayName("a refusal whose body stops flowing is still told as the refusal with its status")
    void aStalledRefusalIsToldInTime() throws IOException {
        try (TransferTestServer server = TransferTestServer.start(
                _ -> Reply.stalled(403, "{\"code\":".getBytes(StandardCharsets.UTF_8)))) {
            assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> call(server.url()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
                        assertThat(failure.arguments()).containsExactly(server.url(), "403", "-");
                    }));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9704")
    @Test
    @DisplayName("a health answer whose body stops flowing is not healthy, and the probe returns")
    void aStalledHealthAnswerIsNotHealthy() throws IOException {
        try (TransferTestServer server = TransferTestServer.start(
                _ -> Reply.stalled("{\"status\":\"UP\"".getBytes(StandardCharsets.UTF_8)));
                SystemHostUpdateHealthProbe probe = new SystemHostUpdateHealthProbe(LIMIT)) {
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
                SystemHostUpdateHealthProbe probe = new SystemHostUpdateHealthProbe(HANG)) {
            CompletableFuture<Void> answered = CompletableFuture.runAsync(() -> answerOnce(server, "99999999999999999999"));
            HostUpdateHealthProbe.ProbeResult result = assertTimeoutPreemptively(HANG, () -> probe.probe(server.getLocalPort()));
            assertThat(result.up()).isFalse();
            answered.join();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9706")
    @Test
    @DisplayName("an answer whose head does not arrive ends with the whole exchange, also when the request has no limit or a longer one")
    void aMissingHeadEndsWithTheWholeExchange() throws IOException {
        // the server takes the connection and never answers
        try (ServerSocket silent = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                HttpClient client = TransferHttp.client()) {
            URI base = URI.create("http://127.0.0.1:" + silent.getLocalPort());
            for (HttpRequest request : List.of(TransferHttp.request(base).GET().build(),
                    TransferHttp.request(base).timeout(Duration.ofHours(1)).GET().build())) {
                assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> transfer.send(client, request, base, LIMIT))
                        .isInstanceOfSatisfying(FailureException.class, failure -> {
                            assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                            assertThat(failure.arguments()).containsExactly(base.toString(), "HttpTimeoutException");
                        }));
            }
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9707")
    @ParameterizedTest
    @ValueSource(strings = {"99999999999999999999", "-5", "abc"})
    @DisplayName("an answer whose Content-Length is no length is a failed transfer, not an unexpected failure")
    void aContentLengthThatIsNoLengthFailsTheTransfer(String length) throws IOException {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            CompletableFuture<Void> answered = CompletableFuture.runAsync(() -> answerOnce(server, length));
            assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> call("http://127.0.0.1:" + server.getLocalPort()))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.ATTACHMENTS_TRANSFER_FAILED)));
            answered.join();
        }
    }

    private static void answerOnce(ServerSocket server, String length) {
        try (Socket socket = server.accept(); OutputStream out = socket.getOutputStream();
                BufferedReader request = new BufferedReader(
                        new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII))) {
            assertThat(request.lines().takeWhile(line -> !line.isEmpty()).toList()).first().asString().startsWith("GET /");
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: " + length + "\r\n\r\n{}").getBytes(StandardCharsets.US_ASCII));
        } catch (IOException clientGone) {
            throw new UncheckedIOException(clientGone);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9708")
    @Test
    @DisplayName("a download may take the time of a call and a second more for every 16 KiB of its size")
    void theTimeOfADownloadGrowsWithItsSize() {
        assertThat(AttachmentsDownloadCommand.wholeDownload(16_383)).isEqualTo(TransferHttp.CALL_TIMEOUT);
        assertThat(AttachmentsDownloadCommand.wholeDownload(163_840))
                .isEqualTo(TransferHttp.CALL_TIMEOUT.plusSeconds(10));
    }
}
