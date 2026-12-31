// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.context.TestConstructor;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.commandline.ErrorCode;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.UsageException;

/**
 * The ticket and the bytes of a file leave the machine over https only; plain http is for a loopback host, and nothing
 * allows more.
 */
@VeridgerKind("UNIT")
@SpringJUnitConfig({TransferEndpoint.class, InstallDefaults.class, PackagedSeed.class})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class TransferEndpointTest {

    private final TransferEndpoint endpoint;

    TransferEndpointTest(TransferEndpoint endpoint) {
        this.endpoint = endpoint;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6255")
    @Test
    @DisplayName("an address that the address rule allows (WebAddressTest) is taken without its path")
    void loopbackMayUsePlainHttpAndEveryHostMayUseHttps() {
        assertThat(endpoint.resolve("http://127.0.0.1:8765/mcp")).isEqualTo(URI.create("http://127.0.0.1:8765"));
        assertThat(endpoint.resolve("HTTPS://example.test:8443/mcp")).isEqualTo(URI.create("https://example.test:8443"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6256")
    @ParameterizedTest
    @ValueSource(strings = {"http://example.test:8765/mcp", "https://[...]", "http://user:secret@127.0.0.1", "http://127.0.0.1?x=1",
            "http://127.0.0.1#fragment"})
    @DisplayName("an address that the address rule refuses, that is no address, or that has user information, a query or a fragment is refused")
    void everyOtherPlainHttpAddressAndEveryUnusableOneIsRefused(String url) {
        assertThatThrownBy(() -> endpoint.resolve(url)).isInstanceOfSatisfying(UsageException.class,
                refused -> assertThat(refused.code()).isEqualTo(ErrorCode.INVALID_OPTION_VALUE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6257")
    @Test
    void withoutAnAddressTheLocalServerAtTheInstalledPortIsUsed() {
        URI local = endpoint.resolve(null);
        assertThat(local.getScheme()).isEqualTo("http");
        assertThat(local.getHost()).isEqualTo("127.0.0.1");
        assertThat(local.getPort()).isPositive();
    }
}
