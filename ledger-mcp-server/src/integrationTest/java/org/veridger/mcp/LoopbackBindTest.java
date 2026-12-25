// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.mockito.ArgumentCaptor;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.mcp.config.LoopbackOnly;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.SharedResources;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.TestPropertySource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * PCS-010, PCS-012: the MCP server listens on loopback ({@code 127.0.0.1}) only, whatever {@code server.address} says. The server of
 * this class is started with {@code server.address=0.0.0.0} (the setting that would open it to the network) and still refuses every
 * connection to an address of this host that is not loopback; the customizer is last in order, so a setting that is applied at the
 * order of the Spring Boot customizers cannot win.
 */
@VeridgerKind("INT")
@McpServerTest
@TestPropertySource(properties = "server.address=0.0.0.0")
@ResourceLock(SharedResources.SERVER_START)
class LoopbackBindTest {

    @LocalServerPort
    private int port;

    @Autowired
    private LoopbackOnly loopbackOnly;

    /** A customizer at the order of the one of Spring Boot that applies {@code server.address}: it sets the address of the setting. */
    private record Setting(InetAddress address) implements WebServerFactoryCustomizer<ConfigurableWebServerFactory>, Ordered {

        @Override
        public void customize(ConfigurableWebServerFactory factory) {
            factory.setAddress(address);
        }

        @Override
        public int getOrder() {
            return 0;
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0598")
    @Test
    @DisplayName("PCS-010 / MCC-017: whatever address a setting gives (every interface, an address of the network, IPv6), the customizer sets 127.0.0.1 last")
    void pcs010_theCustomizerIsLastAndLoopback() throws Exception {
        for (String configured : List.of("0.0.0.0", "::", "192.0.2.1")) {
            List<WebServerFactoryCustomizer<ConfigurableWebServerFactory>> customizers = new ArrayList<>();
            customizers.add(loopbackOnly);
            customizers.add(new Setting(InetAddress.getByName(configured)));
            AnnotationAwareOrderComparator.sort(customizers);
            ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);

            customizers.forEach(customizer -> customizer.customize(factory));

            ArgumentCaptor<InetAddress> address = forClass(InetAddress.class);
            verify(factory, times(2)).setAddress(address.capture());
            assertThat(address.getAllValues()).hasSize(2);
            assertThat(address.getAllValues().getFirst().getHostAddress()).as(configured).isEqualTo(
                    InetAddress.getByName(configured).getHostAddress());
            assertThat(address.getAllValues().getLast().getHostAddress()).as(configured).isEqualTo("127.0.0.1");
        }
        assertThat(loopbackOnly.getOrder()).isEqualTo(Ordered.LOWEST_PRECEDENCE);
        assertThat(LoopbackOnly.address().getAddress()).containsExactly((byte) 127, 0, 0, 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0597")
    @Test
    @DisplayName("PCS-014: no management.server.port, one equal to server.port, or -1 (the endpoints are off) is accepted; a management port other than the server port stops the start with MANAGEMENT_PORT_SEPARATE naming both ports; the messages exist in English and Korean")
    void pcs014_aSeparateManagementPortIsRefused() {
        ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);
        for (MockEnvironment accepted : List.of(new MockEnvironment().withProperty("server.port", "8765"),
                new MockEnvironment().withProperty("server.port", "8765").withProperty("management.server.port", "8765"),
                new MockEnvironment().withProperty("server.port", "8765").withProperty("management.server.port", "-1"),
                new MockEnvironment())) {
            new LoopbackOnly(accepted).customize(factory);
        }

        MockEnvironment separate = new MockEnvironment().withProperty("server.port", "8765")
                .withProperty("management.server.port", "9000");
        assertThatThrownBy(() -> new LoopbackOnly(separate).customize(factory)).isInstanceOfSatisfying(InfrastructureException.class,
                refused -> {
                    assertThat(refused.code()).isEqualTo(InfrastructureCode.MANAGEMENT_PORT_SEPARATE);
                    assertThat(refused.args()).containsExactly("9000", "8765");
                });
        for (Locale locale : List.of(Locale.ENGLISH, Locale.KOREAN)) {
            assertThat(java.util.ResourceBundle.getBundle("messages/ledger-errors", locale).getString("error.MANAGEMENT_PORT_SEPARATE"))
                    .contains("{0}").contains("{1}").contains("/healthz");
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-0596")
    @Test
    @DisplayName("PCS-012: application.yml has no server.address (one place decides, in code, and no default that a setting overrides)")
    void pcs012_noAddressInTheSettings() throws IOException {
        assertThat(java.nio.file.Files.readString(java.nio.file.Path.of("src", "main", "resources", "application.yml")))
                .doesNotContainPattern("(?m)^\\s*address:");
    }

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
