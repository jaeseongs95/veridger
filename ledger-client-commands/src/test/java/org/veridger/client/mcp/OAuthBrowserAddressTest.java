// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.client.ClientErrorCode;
import org.veridger.commandline.FailureException;

/** The address that is given to the browser is checked once more before it is opened. */
@VeridgerKind("UNIT")
class OAuthBrowserAddressTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6355")
    @DisplayName("an https address, and an http address of a loopback host, are given to the browser as they are")
    @ParameterizedTest
    @ValueSource(strings = {"https://auth.example.test/authorize?response_type=code&state=abc", "http://127.0.0.1:8080/authorize",
            "http://localhost/authorize?x=1", "http://[::1]:9/authorize"})
    void anAllowedAddressIsOpened(String address) {
        assertThat(OAuthAccessTokenProvider.browserAddress(address)).isEqualTo(URI.create(address));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6356")
    @DisplayName("a file, a share, a script, ftp, plain http of a remote host and an address without a host are never opened")
    @ParameterizedTest
    @ValueSource(strings = {"file:///C:/Windows/System32/calc.exe", "smb://server/share/x", "javascript:alert(1)",
            "ftp://example.test/authorize", "http://example.test/authorize", "http://10.0.0.5/authorize", "http://0.0.0.0/authorize",
            "mailto:someone@example.test", "/authorize?state=abc"})
    void anyOtherAddressIsRefused(String address) {
        assertThatThrownBy(() -> OAuthAccessTokenProvider.browserAddress(address)).isInstanceOfSatisfying(FailureException.class,
                refused -> assertThat(refused.code()).isEqualTo(ClientErrorCode.MCP_OAUTH_METADATA_FAILED));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6357")
    @DisplayName("when the resource requires https, only https is allowed and plain http loopback addresses are refused")
    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:8080/authorize", "http://localhost/authorize?x=1", "http://[::1]:9/authorize"})
    void loopbackHttpIsRefusedWhenHttpsIsRequired(String address) {
        assertThat(OAuthAccessTokenProvider.browserAddress("https://auth.example.test/authorize?response_type=code", true))
                .isEqualTo(URI.create("https://auth.example.test/authorize?response_type=code"));
        assertThatThrownBy(() -> OAuthAccessTokenProvider.browserAddress(address, true)).isInstanceOfSatisfying(
                FailureException.class,
                refused -> assertThat(refused.code()).isEqualTo(ClientErrorCode.MCP_OAUTH_METADATA_FAILED));
    }
}
