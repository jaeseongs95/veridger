// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.mcp.config.LoopbackOnly;
import org.veridger.mcp.support.McpConfiguredServerTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * PCS-010, PCS-012: the MCP server listens on loopback ({@code 127.0.0.1}) only, whatever {@code server.address} says. The server of
 * this class is started with {@code server.address=0.0.0.0} (the setting that would open it to the network) and still refuses every
 * connection to an address of this host that is not loopback.
 */
@VeridgerKind("INT")
@McpConfiguredServerTest
class LoopbackBindTest {

    @LocalServerPort
    private int port;

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0599")
    @Test
    @DisplayName("PCS-012 / MCC-017: with server.address=0.0.0.0 the server accepts a connection on 127.0.0.1 and refuses one on every other address of this host (skipped, an assumption, when the host has no other IPv4 address)")
    void pcs012_onlyLoopbackAccepts() throws IOException, InterruptedException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(LoopbackOnly.address(), port), 2000);
            assertThat(socket.isConnected()).isTrue();
        }
        List<InetAddress> others = NetworkInterface.networkInterfaces().filter(network -> {
            try {
                return network.isUp() && !network.isLoopback();
            } catch (IOException e) {
                return false;
            }
        }).flatMap(NetworkInterface::inetAddresses).filter(address -> address instanceof Inet4Address && !address.isLoopbackAddress()
                && !address.isLinkLocalAddress()).toList();
        assumeFalse(others.isEmpty(), "this host has no IPv4 address besides loopback: the refusal on another address cannot be tried");

        List<Callable<InetAddress>> connections = others.stream().map(this::connectionTo).toList();
        // all at once: Windows tries a refused connection again for about as long as the time limit, one address after the other
        // would take that long each
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            assertThat(pool.invokeAll(connections)).allSatisfy(attempt -> {
                assertThat(attempt.state()).as("an address of %s that is not loopback was refused", others)
                        .isEqualTo(Future.State.FAILED);
                assertThat(attempt.exceptionNow()).isInstanceOf(IOException.class);
            });
        }
    }

    /** Connects to the port of the server on the address, and answers the address when the server accepted. */
    private Callable<InetAddress> connectionTo(InetAddress address) {
        return () -> {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(address, port), 2000);
            }
            return address;
        };
    }
}
