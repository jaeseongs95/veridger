// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.hookclient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.net.URI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.testing.Waits;

/** The rule for every address a program of the client side connects to or opens: {@code https}, or {@code http} for a loopback host only. */
@VeridgerKind("UNIT")
class WebAddressTest {

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6373")
    @DisplayName("https of any host and http of a loopback host are allowed; every other address is not")
    @ParameterizedTest
    @ValueSource(strings = {"https://example.test", "HTTPS://Example.Test/mcp", "https://10.0.0.5:8443/x?y=1", "https://[2001:db8::1]",
            "https://127.0.0.1", "http://localhost", "http://LOCALHOST:8080/mcp", "http://127.0.0.1:8765", "http://127.1.2.3",
            "http://[::1]:9", "http://[0:0:0:0:0:0:0:1]", "http://[::ffff:127.0.0.1]", "HTTP://127.0.0.1"})
    void allowed(String address) {
        assertThat(WebAddress.isAllowed(URI.create(address))).as(address).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6374")
    @DisplayName("http of another host, another scheme, an opaque address, no host and no scheme are not allowed")
    @ParameterizedTest
    @ValueSource(strings = {"http://example.test", "http://example.test:80/mcp", "http://10.0.0.5", "http://192.168.1.2:8765",
            "http://0.0.0.0", "http://[2001:db8::1]", "http://[::ffff:10.0.0.5]", "http://localhost.example.test",
            "http://127.0.0.1.example.test", "https://256.1.1.1", "ftp://127.0.0.1", "file:///C:/Windows/System32/calc.exe",
            "smb://server/share", "javascript:alert(1)", "mailto:someone@example.test", "https:///no-host", "http:/no-host",
            "/relative/path", "//example.test/path"})
    void notAllowed(String address) {
        assertThat(WebAddress.isAllowed(URI.create(address))).as(address).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6375")
    @Test
    void remoteRequiresANonLoopbackHost() {
        assertThat(WebAddress.isRemote(URI.create("https://example.test/mcp"))).isTrue();
        assertThat(WebAddress.isRemote(URI.create("https://10.0.0.5:8443/mcp"))).isTrue();
        assertThat(WebAddress.isRemote(URI.create("http://127.0.0.1:8080/mcp"))).isFalse();
        assertThat(WebAddress.isRemote(URI.create("https://localhost/mcp"))).isFalse();
        assertThat(WebAddress.isRemote(URI.create("http://[::1]:8080/mcp"))).isFalse();
        assertThat(WebAddress.isRemote(URI.create("https:///no-host"))).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6376")
    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "0.0.0.0", "255.255.255.255", "1.2.3.4", "::1", "0:0:0:0:0:0:0:1", "2001:db8::1", "::",
            "::ffff:127.0.0.1", "1:2:3:4:5:6:1.2.3.4", "FE80::ABCD"})
    void anAddressOfFourNumbersOrOfIpv6IsALiteral(String name) {
        assertThat(WebAddress.isLiteral(name)).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6377")
    @ParameterizedTest
    @ValueSource(strings = {"", ".", "...", "....", "1.2.3", "1.2.3.4.5", "1..2.3", ".1.2.3", "1.2.3.", "1234.1.1.1", "a.b.c.d",
            "localhost", "example.test", "127.0.0.1.example.test", "12345", "abcdef", "::g", "::1%eth0", "::1 ", "[::1]",
            "256.1.1.1", "999.0.0.1", "1.1.1.256", ":", ":::", "a:", ":.", "1.2.3.4:", "1.:", ":1.2.3.4.5.6", "1:2:3:4:5:6:7:8:9",
            "١.٢.٣.٤"})
    void anythingElseIsNotALiteral(String name) {
        assertThat(WebAddress.isLiteral(name)).isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6378")
    @Test
    void aLongColonOrDotTextIsJudgedInLinearTime() {
        // Long enough that a judgement that grows with the square of the length would take hours, so the bound only ends a
        // stuck run: a linear one is done in moments on any machine.
        int length = 5_000_000;
        String colons = ":".repeat(length);
        assertTimeoutPreemptively(Waits.STUCK, () -> {
            assertThat(WebAddress.isLiteral(colons)).isFalse();
            assertThat(WebAddress.isLiteral(colons + "x")).isFalse();
            assertThat(WebAddress.isLiteral("a".repeat(length) + "g")).isFalse();
            assertThat(WebAddress.isLiteral(".".repeat(length))).isFalse();
            assertThat(WebAddress.isLiteral("1.".repeat(length / 2))).isFalse();
        });
    }
}
