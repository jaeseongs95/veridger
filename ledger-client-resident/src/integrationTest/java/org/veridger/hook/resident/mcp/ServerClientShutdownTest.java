// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hook.resident.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.LazyInitializationBeanFactoryPostProcessor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.web.client.RestClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.Waits;

/** The client of the MCP address to the server when the program ends while the server has not answered. */
@VeridgerKind("INT")
class ServerClientShutdownTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10785")
    @Test
    @DisplayName("the program ends although a request of the MCP address to the server has no answer yet, and the request ends with it")
    void theEndOfTheProgramDoesNotWaitForTheServer() throws Exception {
        try (AnnotationConfigApplicationContext program = new AnnotationConfigApplicationContext();
                ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            program.addBeanFactoryPostProcessor(new LazyInitializationBeanFactoryPostProcessor());
            program.registerBean(RestClient.Builder.class, () -> RestClient.builder());
            program.register(McpConfiguration.class);
            program.refresh();
            RestClient server = program.getBean("serverClient", RestClient.class);
            URI uri = new URI("http", null, silent.getInetAddress().getHostAddress(), silent.getLocalPort(), "/", null, null);
            CompletableFuture<?> answer = CompletableFuture.supplyAsync(() -> server.get().uri(uri).retrieve().toBodilessEntity(),
                    call -> Thread.ofPlatform().daemon().start(call));
            // the request is in flight while the connection is held; closing it ends a wait for the answer
            try (Socket _ = silent.accept()) {
                Thread end = Thread.ofPlatform().daemon().start(program::close);

                assertThat(end.join(Waits.STUCK)).isTrue();
                assertThat(answer).failsWithin(Waits.STUCK);
            }
        }
    }
}
