// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.attachment.TransferClientConfiguration;
import org.veridger.testing.Waits;

/** The HTTP clients of a program when the program ends while a server has not answered. */
@VeridgerKind("INT")
class HttpClientShutdownTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWRD05")
    @ParameterizedTest
    @ValueSource(classes = { TransferClientConfiguration.class, ClientProcessConfiguration.class })
    @DisplayName("the program ends although a request of its HTTP client has no answer yet")
    void theEndOfTheProgramDoesNotWaitForARequest(Class<?> configuration) throws Exception {
        try (AnnotationConfigApplicationContext program = new AnnotationConfigApplicationContext(configuration);
                ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            URI uri = new URI("http", null, silent.getInetAddress().getHostAddress(), silent.getLocalPort(), "/", null, null);
            CompletableFuture<HttpResponse<Void>> answer = program.getBean(HttpClient.class)
                    .sendAsync(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.discarding());
            // the request is in flight while the connection is held; closing it ends a wait for the answer
            try (Socket _ = silent.accept()) {
                Thread end = Thread.ofPlatform().daemon().start(program::close);

                assertThat(end.join(Waits.STUCK)).isTrue();
                assertThat(answer).failsWithin(Waits.STUCK);
            }
        }
    }
}
