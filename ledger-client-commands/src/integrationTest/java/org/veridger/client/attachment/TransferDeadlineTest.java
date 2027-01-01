// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.HttpConnections;
import org.veridger.client.support.SilentBody;
import org.veridger.commandline.FailureException;
import org.veridger.commandline.testing.TransferTestServer;
import org.veridger.commandline.testing.TransferTestServer.Reply;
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

    // a server of this test never answers: the end of the client does not wait for it
    private final HttpClient client = HttpConnections.clientOfThisProcess();
    private final TransferHttp transfer = new TransferHttp(JsonMapper.builder().build(), client, TransferHttp.busyWaits());

    @AfterEach
    void endTheClient() {
        client.shutdownNow();
    }

    private void call(String url) {
        call(url, LIMIT);
    }

    private void call(String url, Duration timeout) {
        URI base = URI.create(url);
        HttpRequest request = TransferHttp.request(base).timeout(timeout).GET().build();
        transfer.answer(base, transfer.send(request, base), Object.class);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9702")
    @Test
    @DisplayName("a success whose body stops flowing is a failed transfer once the time of the call is over")
    void aStalledSuccessFailsInTime() throws IOException {
        try (TransferTestServer server = TransferTestServer.start(
                _ -> Reply.stalled("{\"a\":".getBytes(StandardCharsets.UTF_8)))) {
            assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> call(server.url()))
                    .isInstanceOfSatisfying(FailureException.class, failure -> {
                        assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
                        assertThat(failure.getCause()).isInstanceOf(IOException.class);
                    }));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9703")
    @Test
    @DisplayName("a refusal whose body stops flowing is still told as the refusal with its status")
    void aStalledRefusalIsToldInTime() throws IOException, InterruptedException {
        // the head is there without a network, so the time of the call can only run out on the silent body
        HttpResponse<InputStream> head = mock();
        when(head.statusCode()).thenReturn(403);
        when(head.body()).thenReturn(new SilentBody("{\"code\":"));
        HttpClient answering = mock(HttpClient.class);
        doReturn(head).when(answering).send(any(), any());
        TransferHttp refused = new TransferHttp(JsonMapper.builder().build(), answering, TransferHttp.busyWaits());
        URI base = URI.create("http://127.0.0.1:1");
        HttpRequest request = TransferHttp.request(base).timeout(LIMIT).GET().build();

        assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> refused.send(request, base).close())
                .isInstanceOfSatisfying(FailureException.class, failure -> {
                    assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_REFUSED);
                    assertThat(failure.arguments()).containsExactly(base.toString(), "403", "-");
                }));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9706")
    @Test
    @DisplayName("an answer whose head does not arrive ends with the whole exchange, also when the request has no limit or a longer one")
    void aMissingHeadEndsWithTheWholeExchange() throws IOException {
        // the server takes the connection and never answers
        try (ServerSocket silent = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
            URI base = URI.create("http://127.0.0.1:" + silent.getLocalPort());
            for (HttpRequest request : List.of(TransferHttp.request(base).GET().build(),
                    TransferHttp.request(base).timeout(Duration.ofHours(1)).GET().build())) {
                assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> transfer.send(request, base, LIMIT).close())
                        .isInstanceOfSatisfying(FailureException.class, failure -> {
                            assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED);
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
            assertTimeoutPreemptively(HANG, () -> assertThatThrownBy(() -> call("http://127.0.0.1:" + server.getLocalPort(), HANG))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_FAILED)));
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
        assertThat(DownloadClient.wholeDownload(16_383)).isEqualTo(TransferHttp.CALL_TIMEOUT);
        assertThat(DownloadClient.wholeDownload(163_840))
                .isEqualTo(TransferHttp.CALL_TIMEOUT.plusSeconds(10));
    }
}
