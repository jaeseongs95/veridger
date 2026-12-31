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
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.InstallDefaults;
import org.veridger.commandline.PackagedSeed;
import org.veridger.commandline.UsageException;

/**
 * the address that the server gives in the data object of {@code artifact_begin} and {@code artifact_read}
 * ({@code transferUrl}) is the server of a transfer when there is no {@code --url}, and is held to exactly the rules of
 * {@code --url}: https, or plain http on this machine, nothing else. {@code --url} always wins.
 */
@VeridgerKind("UNIT")
@SpringJUnitConfig({TransferEndpoint.class, InstallDefaults.class, PackagedSeed.class})
@TestConstructor(autowireMode = TestConstructor.AutowireMode.ALL)
class TransferEndpointAdvertisedTest {

    private final TransferEndpoint endpoint;

    TransferEndpointAdvertisedTest(TransferEndpoint endpoint) {
        this.endpoint = endpoint;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6252")
    @Test
    @DisplayName("without --url the address of the data object is the server; --url wins over it, also over one that would be refused; no address of either kind is the local server")
    void theOrderOfTheAddresses() {
        assertThat(endpoint.resolve(null, "https://ledger.example.org")).isEqualTo(URI.create("https://ledger.example.org"));
        assertThat(endpoint.resolve(null, "https://ledger.example.org:8443/mcp")).isEqualTo(URI.create("https://ledger.example.org:8443"));
        assertThat(endpoint.resolve("https://own.example.org", "https://ledger.example.org")).isEqualTo(URI.create("https://own.example.org"));
        assertThat(endpoint.resolve("https://own.example.org", "http://remote.example.test")).isEqualTo(URI.create("https://own.example.org"));
        assertThat(endpoint.resolve(null, null)).isEqualTo(endpoint.resolve(null));
        assertThat(endpoint.resolve(null, "")).isEqualTo(endpoint.resolve(null));
        assertThat(endpoint.resolve(null, "  ")).isEqualTo(endpoint.resolve(null));
        assertThat(endpoint.resolve("https://own.example.org", null)).isEqualTo(URI.create("https://own.example.org"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6253")
    @Test
    @DisplayName("plain http is accepted from the data object for this machine only")
    void httpOfThisMachine() {
        assertThat(endpoint.resolve(null, "http://127.0.0.1:8765")).isEqualTo(URI.create("http://127.0.0.1:8765"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6254")
    @ParameterizedTest
    @ValueSource(strings = {"http://example.test", "https://user:secret@example.test", "not a url"})
    @DisplayName("an address of the data object that --url would refuse is ATTACHMENTS_TRANSFER_URL_INVALID, and says nothing of its value")
    void everyOtherAddressIsRefused(String advertised) {
        assertThatThrownBy(() -> endpoint.resolve(null, advertised)).isInstanceOfSatisfying(UsageException.class, refused -> {
            assertThat(refused.code()).isEqualTo(ClientErrorCode.ATTACHMENTS_TRANSFER_URL_INVALID);
            assertThat(refused.arguments()).isEmpty();
        });
    }
}
