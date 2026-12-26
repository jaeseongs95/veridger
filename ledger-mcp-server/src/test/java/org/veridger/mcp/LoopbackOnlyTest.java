// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentCaptor.forClass;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.veridger.domain.error.InfrastructureCode;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.mcp.config.LoopbackOnly;
import org.springframework.boot.web.server.ConfigurableWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.mock.env.MockEnvironment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * PCS-010, PCS-012, PCS-014: the address and the port of the server are decided in {@link LoopbackOnly} and not by a setting. That
 * the running server listens on loopback only is held by {@code LoopbackBindTest}.
 */
@VeridgerKind("UNIT")
class LoopbackOnlyTest {

    private final LoopbackOnly loopbackOnly = new LoopbackOnly(new MockEnvironment());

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7894")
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7895")
    @Test
    @DisplayName("PCS-014: no management.server.port, one equal to server.port, or -1 (the endpoints are off) is accepted; a management port other than the server port, or a free one (0) even beside a free server port, stops the start with MANAGEMENT_PORT_SEPARATE naming both ports; the messages exist in English and Korean")
    void pcs014_aSeparateManagementPortIsRefused() {
        ConfigurableWebServerFactory factory = mock(ConfigurableWebServerFactory.class);
        for (MockEnvironment accepted : List.of(new MockEnvironment().withProperty("server.port", "8765"),
                new MockEnvironment().withProperty("server.port", "8765").withProperty("management.server.port", "8765"),
                new MockEnvironment().withProperty("server.port", "8765").withProperty("management.server.port", "-1"),
                new MockEnvironment())) {
            new LoopbackOnly(accepted).customize(factory);
        }

        MockEnvironment free = new MockEnvironment().withProperty("server.port", "0").withProperty("management.server.port", "0");
        assertThatThrownBy(() -> new LoopbackOnly(free).customize(factory)).as("two free ports are two ports")
                .isInstanceOfSatisfying(InfrastructureException.class,
                        refused -> assertThat(refused.code()).isEqualTo(InfrastructureCode.MANAGEMENT_PORT_SEPARATE));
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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7896")
    @Test
    @DisplayName("PCS-012: application.yml has no server.address (one place decides, in code, and no default that a setting overrides)")
    void pcs012_noAddressInTheSettings() throws IOException {
        assertThat(java.nio.file.Files.readString(java.nio.file.Path.of("src", "main", "resources", "application.yml")))
                .doesNotContainPattern("(?m)^\\s*address:");
    }
}
