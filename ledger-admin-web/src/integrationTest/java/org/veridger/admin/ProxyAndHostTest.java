// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.RemoteAddressProbe;
import org.veridger.admin.support.RealHttp;
import org.veridger.admin.support.RealHttp.Reply;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.env.Environment;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;

/**
 * ADM-026, ADM-049 and ADM-051 (security audit D1, D2): what Tomcat believes of the forwarding headers, against a real server.
 * The proxy of the host is {@code 127.0.0.1}; a client that connects from another address, even another loopback
 * address, is not the proxy and chooses neither the client address the application sees nor the host the firewall checks (the
 * address is only for the records: there is no limit per address, LGN-013).
 */
@VeridgerKind("INT")
@AdminServerTest
class ProxyAndHostTest {

    private static final String WRONG = "wrong-wrong-wrong-wrong";

    @LocalServerPort
    private int port;

    @Autowired
    private RemoteAddressProbe probe;

    @Autowired
    private Environment environment;

    private Reply bearer(RealHttp http, String token, String forwardedFor) {
        return http.get("/api/session", "Accept", "application/json", "Authorization", "Bearer " + token,
                "X-Forwarded-For", forwardedFor);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7851")
    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "0:0:0:0:0:0:0:1", "::1"})
    @DisplayName("ADM-049: the trusted proxies are the loopback address of the host")
    void adm049_loopbackIsTrusted(String proxy) {
        assertThat(proxies().matcher(proxy).matches()).isTrue();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7852")
    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.2", "127.1.2.3", "10.1.2.3", "192.168.1.1", "172.16.0.1", "172.31.255.255",
        "100.64.0.1", "169.254.1.1", "203.0.113.9", "2001:db8::1", "::2"})
    @DisplayName("ADM-049: no other address, also no private network and no other loopback address, is a trusted proxy")
    void adm049_nothingElseIsTrusted(String peer) {
        assertThat(proxies().matcher(peer).matches()).as(peer).isFalse();
    }

    private Pattern proxies() {
        return Pattern.compile(environment.getRequiredProperty("server.tomcat.remoteip.internal-proxies"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7853")
    @Test
    @DisplayName("ADM-049 (changed by PSEC, LGN-013): a peer that is not the proxy cannot choose the client address the application sees with X-Forwarded-For: it is the address of the connection, whatever the header says")
    void adm049_anUntrustedPeerCannotChooseItsAddress() {
        RealHttp attacker = new RealHttp(port, InetAddress.ofLiteral("127.0.0.2"));
        int before = probe.seen().size();

        Reply answer = bearer(attacker, WRONG, "203.0.113.1");

        assertThat(answer.status()).isEqualTo(401);
        assertThat(probe.seen().subList(before, probe.seen().size())).containsExactly("127.0.0.2");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7854")
    @Test
    @DisplayName("ADM-049 (changed by PSEC, LGN-013): the proxy of the host does tell the client address: the application sees the forwarded address, for the records, not for a limit")
    void adm049_theProxyTellsTheClientAddress() {
        RealHttp proxy = new RealHttp(port);
        int before = probe.seen().size();

        Reply client = bearer(proxy, WRONG, "198.51.100.77");
        Reply otherClient = bearer(proxy, AdminTestSettings.TOKEN, "198.51.100.78");

        assertThat(client.status()).isEqualTo(401);
        assertThat(otherClient.status()).isEqualTo(200);
        assertThat(probe.seen().subList(before, probe.seen().size())).containsExactly("198.51.100.77", "198.51.100.78");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7671")
    @Test
    @DisplayName("ADM-026: X-Forwarded-Proto: https from the trusted proxy makes the request one over HTTPS (whose session cookie is Secure whatever the setting says); without it, no")
    void adm026_theProxyTellsThatTheRequestCameOverHttps() {
        RealHttp proxy = new RealHttp(port);
        int before = probe.secure().size();

        proxy.get("/api/session", "X-Forwarded-Proto", "https", "X-Forwarded-For", "203.0.113.9");
        proxy.get("/api/session");

        assertThat(probe.secure().subList(before, probe.secure().size())).containsExactly(true, false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7672")
    @Test
    @DisplayName("ADM-026: X-Forwarded-Proto: https from a peer that is not a trusted proxy is ignored")
    void adm026_anUntrustedPeerCannotClaimHttps() {
        RealHttp peer = new RealHttp(port, InetAddress.ofLiteral("127.0.0.2"));
        int before = probe.secure().size();

        peer.get("/api/session", "X-Forwarded-Proto", "https", "X-Forwarded-For", "203.0.113.9");

        assertThat(probe.secure().subList(before, probe.secure().size())).containsExactly(false);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7855")
    @Test
    @DisplayName("ADM-051: a forwarded host does not change the host the firewall checks: an unlisted Host with a listed "
            + "X-Forwarded-Host is refused, a listed Host with an unlisted X-Forwarded-Host is served")
    void adm051_theForwardedHostIsNotBelieved() {
        RealHttp http = new RealHttp(port);

        Reply forged = http.get("/healthz", "Host", "rebinding.example", "X-Forwarded-Host", "localhost", "Accept",
                "application/json");
        Reply ignored = http.get("/healthz", "Host", "localhost", "X-Forwarded-Host", "rebinding.example", "Accept",
                "application/json");

        assertThat(forged.status()).isEqualTo(403);
        assertThat(forged.body()).contains("\"DNS_REBINDING_BLOCKED\"");
        assertThat(ignored.status()).isEqualTo(200);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-7856")
    @Test
    @DisplayName("ADM-079: the names that the forwarded host and port were moved to are not believed either: an unlisted Host with a listed X-Ledger-Ignored-Forwarded-Host (and -Port) is refused with 403 DNS_REBINDING_BLOCKED, as a script of a rebound page could send it from the machine of the proxy")
    void adm051_theRenamedForwardedHeadersAreNotBelieved() {
        RealHttp http = new RealHttp(port);

        Reply host = http.get("/healthz", "Host", "rebinding.example", "X-Ledger-Ignored-Forwarded-Host", "localhost",
                "Accept", "application/json");
        Reply hostAndPort = http.get("/healthz", "Host", "rebinding.example", "X-Ledger-Ignored-Forwarded-Host",
                "localhost", "X-Ledger-Ignored-Forwarded-Port", "8865", "Accept", "application/json");

        assertThat(host.status()).isEqualTo(403);
        assertThat(host.body()).contains("\"DNS_REBINDING_BLOCKED\"");
        assertThat(hostAndPort.status()).isEqualTo(403);
    }
}
