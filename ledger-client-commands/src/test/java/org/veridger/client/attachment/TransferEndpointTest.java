// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.attachment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
class TransferEndpointTest {

    private final TransferEndpoint endpoint = new TransferEndpoint(new InstallDefaults(new PackagedSeed()));

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6255")
    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8765", "http://LOCALHOST", "http://127.0.0.1:8765/mcp",
            "http://127.1.2.3", "http://[::1]:8765", "http://[0:0:0:0:0:0:0:1]", "http://[::ffff:127.0.0.1]", "https://example.test",
            "https://example.test:8443/mcp", "HTTPS://Example.Test", "https://127.0.0.1:9", "https://10.0.0.5"})
    void loopbackMayUsePlainHttpAndEveryHostMayUseHttps(String url) {
        URI resolved = endpoint.resolve(url);
        assertThat(resolved.getPath()).isEmpty();
        assertThat(resolved.getScheme()).isIn("http", "https");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6256")
    @ParameterizedTest
    @ValueSource(strings = {"http://example.test", "http://example.test:8765/mcp", "http://10.0.0.5", "http://192.168.1.2:8765",
            "http://[2001:db8::1]", "http://[::ffff:10.0.0.5]", "https://[...]", "https://[1.2.3.4]", "http://localhost.example.test", "http://127.0.0.1.example.test", "http://0.0.0.0",
            "https://256.1.1.1", "ftp://127.0.0.1", "127.0.0.1:8765", "https:///nohost", "http:/nohost", "http://user:secret@127.0.0.1",
            "http://127.0.0.1?x=1", "http://127.0.0.1#fragment"})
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
