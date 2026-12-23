// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthUriPolicy;

/**
 * OAP-01: the addresses of the authorization server and of the protected resource (issuer, public {@code /mcp} URL,
 * authorization endpoint, the resource URL of the admin web) are {@code https}; plain {@code http} is accepted for a
 * loopback host only (RFC 8414 section 2, OAuth 2.1 TLS requirement).
 */
@VeridgerKind("UNIT")
class OAuthServerUrlPolicyTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1354")
    @ParameterizedTest
    @ValueSource(strings = {
        "http://ledger.example.test/mcp",
        "http://ledger.example.test:8765/mcp",
        "HTTP://LEDGER.EXAMPLE.COM/mcp",
        "http://10.0.0.5:8765/mcp",
        "http://192.168.1.10/oauth/authorize",
        "http://[2001:db8::1]:8765/mcp",
        "http://127.0.0.1.example.com/mcp",
        "http://localhost.example.com/mcp",
        "http://128.0.0.1/mcp",
        "http://127.0.0/mcp",
        "http://127.0.0.1.5/mcp",
        "http://127.256.0.1/mcp",
        "http://127.0.0.1000/mcp",
        "http://127.0.x.1/mcp",
        "http://127..0.1/mcp"
    })
    @DisplayName("OAP-01: a non-loopback http address is refused as a server address")
    void nonLoopbackHttpIsRefused(String raw) {
        assertThat(OAuthUriPolicy.canonicalHttpUri(raw)).isEmpty();
        assertThat(OAuthUriPolicy.originOf(raw)).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1355")
    @ParameterizedTest
    @CsvSource({
        "https://ledger.example.com/mcp, https://ledger.example.com/mcp",
        "HTTPS://Ledger.Example.COM:443/mcp/, https://ledger.example.com/mcp",
        "https://10.0.0.5:8443/mcp, https://10.0.0.5:8443/mcp",
        "http://127.0.0.1:8765/mcp, http://127.0.0.1:8765/mcp",
        "http://127.10.20.30:8765/mcp, http://127.10.20.30:8765/mcp",
        "http://127.255.255.255/mcp, http://127.255.255.255/mcp",
        "http://localhost:8765/mcp, http://localhost:8765/mcp",
        "HTTP://LOCALHOST:80/mcp, http://localhost/mcp",
        "http://[::1]:8765/mcp, http://[::1]:8765/mcp"
    })
    @DisplayName("OAP-01: https and loopback http addresses are accepted and normalized")
    void httpsAndLoopbackHttpAreAccepted(String raw, String canonical) {
        assertThat(OAuthUriPolicy.canonicalHttpUri(raw)).contains(canonical);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1356")
    @ParameterizedTest
    @CsvSource({
        "https://ledger.example.com:8443/mcp, https://ledger.example.com:8443",
        "http://127.0.0.1:8765/mcp, http://127.0.0.1:8765",
        "http://localhost/mcp, http://localhost"
    })
    @DisplayName("OAP-01: the issuer is the origin of an accepted public URL")
    void issuerIsTheOriginOfAnAcceptedUrl(String raw, String origin) {
        assertThat(OAuthUriPolicy.originOf(raw)).contains(origin);
    }
}
