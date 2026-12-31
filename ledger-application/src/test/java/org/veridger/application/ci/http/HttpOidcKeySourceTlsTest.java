// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import org.apache.hc.core5.ssl.SSLContexts;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.cert.CertPathBuilderException;
import java.security.cert.CertificateException;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import javax.net.ssl.SSLHandshakeException;
import org.apache.hc.core5.util.Timeout;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.ci.OidcKeySource;
import org.veridger.application.support.TestBeans;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.testing.Waits;
import tools.jackson.databind.json.JsonMapper;

/**
 * The HTTPS exchange of {@link HttpOidcKeySource} with a real server on the loopback address: the certificate must be trusted and
 * name the host of the URI, and every request goes to the address that was looked up and checked.
 */
@VeridgerKind("UNIT")
class HttpOidcKeySourceTlsTest {

    /** The loader of the keys with the clock and the network of the test. */
    private static HttpOidcKeySource source(OidcTrustRepository trusts, Clock clock, OidcHttpTransport transport,
            OidcHttpTransport.HostResolver resolver) {
        return TestBeans.assemble(HttpOidcKeySource.class, List.of(trusts, JsonMapper.builder().build(), clock, transport,
                resolver));
    }

    /** Reserved (RFC 2606): no resolver answers it, so only the given address can be the server reached. */
    private static final String HOST = "issuer.invalid";
    private static final Duration LIMIT = Waits.STUCK;
    private static final List<InetAddress> LOOPBACK = List.of(InetAddress.getLoopbackAddress());
    /** A nanosecond clock that does not advance: the load of the machine cannot reach the deadline of an exchange. */
    private static final LongSupplier FROZEN_NANOS = () -> 0L;
    /** The limit of a connection where the test is not about it: a busy machine answers a handshake within it. */
    private static final Timeout BUSY_MACHINE = Timeout.ofMinutes(1);

    /** An issuer at the loopback address that writes down the Host and the path of the requests it gets. */
    private static final class Issuer implements AutoCloseable {
        private final HttpsServer server;
        private final List<String> requests = new CopyOnWriteArrayList<>();

        Issuer(SelfSignedIdentity identity, String keys) throws IOException, GeneralSecurityException {
            server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setHttpsConfigurator(new HttpsConfigurator(identity.server()));
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                requests.add(exchange.getRequestHeaders().getFirst("Host") + path);
                byte[] body = ("/jwks".equals(path) ? keys : "{\"issuer\":\"" + uri() + "\",\"jwks_uri\":\"" + uri() + "/jwks\"}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
        }

        String authority() {
            return HOST + ":" + server.getAddress().getPort();
        }

        String uri() {
            return "https://" + authority();
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private static OidcHttpTransport transportTrusting(SelfSignedIdentity identity)
            throws IOException, GeneralSecurityException {
        var tls = identity.trustingClient();
        return new PinnedOidcTransport(FROZEN_NANOS,
                (uri, addresses, _) -> new PinnedHttpClients(() -> tls).client(uri, addresses, BUSY_MACHINE));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7641")
    @Test
    @DisplayName("the keys of an issuer are read over HTTPS from the address of one lookup: a host whose next answer is another "
            + "address is not looked up again for the second request")
    void bothRequestsGoToTheAddressOfOneLookup() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        RSAPublicKey key = (RSAPublicKey) generator.generateKeyPair().getPublic();
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String keys = "{\"keys\":[{\"kty\":\"RSA\",\"kid\":\"k1\",\"alg\":\"RS256\",\"n\":\""
                + encoder.encodeToString(key.getModulus().toByteArray()) + "\",\"e\":\""
                + encoder.encodeToString(key.getPublicExponent().toByteArray()) + "\"}]}";
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer(anyString())).thenReturn(true);
        AtomicInteger lookups = new AtomicInteger();
        // the first answer is the server of the test, every later one an address of the documentation block
        OidcHttpTransport.HostResolver changing = _ -> new InetAddress[] {lookups.getAndIncrement() == 0
                ? InetAddress.getLoopbackAddress() : InetAddress.getByAddress(new byte[] {(byte) 192, 0, 2, 1})};
        SelfSignedIdentity identity = SelfSignedIdentity.forHost(HOST);

        try (Issuer issuer = new Issuer(identity, keys)) {
            HttpOidcKeySource source = source(trusts,                     Clock.fixed(Instant.parse("2026-12-10T12:00:00Z"), ZoneOffset.UTC), transportTrusting(identity), changing);

            List<OidcKeySource.VerificationKey> resolved = source.resolveKeys(issuer.uri(), "k1", true);

            assertThat(resolved).singleElement().satisfies(found -> {
                assertThat(found.kid()).isEqualTo("k1");
                assertThat(found.publicKey()).isEqualTo(key);
            });
            assertThat(issuer.requests).containsExactly(issuer.authority() + "/.well-known/openid-configuration",
                    issuer.authority() + "/jwks");
            assertThat(lookups).hasValue(1);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7642")
    @Test
    @DisplayName("a trusted certificate that names another host is refused in the handshake, before any request is sent")
    void aCertificateOfAnotherHostIsRefused() throws Exception {
        SelfSignedIdentity other = SelfSignedIdentity.forHost("other.invalid");
        try (Issuer issuer = new Issuer(other, "{}")) {
            OidcHttpTransport transport = transportTrusting(other);

            // the check of the name fails with a plain CertificateException; an untrusted certificate fails with a subclass of it
            assertThatThrownBy(() -> transport.get(URI.create(issuer.uri() + "/jwks"), LOOPBACK, LIMIT, 1024))
                    .isInstanceOf(SSLHandshakeException.class)
                    .hasRootCauseExactlyInstanceOf(CertificateException.class);
            assertThat(issuer.requests).isEmpty();
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7643")
    @Test
    @DisplayName("the transport of the server trusts the certificates of the JVM only: a self-signed one is refused in the "
            + "handshake, although it names the host")
    void aSelfSignedCertificateIsRefusedByDefault() throws Exception {
        try (Issuer issuer = new Issuer(SelfSignedIdentity.forHost(HOST), "{}")) {
            OidcHttpTransport transport = new PinnedOidcTransport(FROZEN_NANOS, new PinnedHttpClients(SSLContexts::createDefault));

            assertThatThrownBy(() -> transport.get(URI.create(issuer.uri() + "/jwks"), LOOPBACK, LIMIT, 1024))
                    .isInstanceOf(SSLHandshakeException.class)
                    .hasRootCauseInstanceOf(CertPathBuilderException.class);
            assertThat(issuer.requests).isEmpty();
        }
    }
}
