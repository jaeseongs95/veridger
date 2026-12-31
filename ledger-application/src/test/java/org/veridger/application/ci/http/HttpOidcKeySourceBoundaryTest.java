// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import org.apache.hc.core5.ssl.SSLContexts;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.ci.OidcKeySource;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.testing.Waits;
import tools.jackson.databind.json.JsonMapper;

/**
 * Security boundary tests for {@link HttpOidcKeySource}: issuer registration gating, HTTPS-only URI checks,
 * exact host/port pinning for {@code jwks_uri}, DNS SSRF filtering (IPv4 private/CGNAT/link-local/reserved, IPv6
 * ULA, and IPv4-mapped IPv6), JWK parsing (RSA >= 2048 & EC P-256), cache TTL & {@code kid}-miss cooldown, bounded
 * cache eviction, and real loopback HTTP transport checks for no-redirect and response-size caps.
 */
@VeridgerKind("UNIT")
class HttpOidcKeySourceBoundaryTest {

    private static final Instant START = Instant.parse("2026-12-10T12:00:00Z");
    private static final LedgerJson JSON = new LedgerJson(JsonMapper.builder().build());
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();
    private static final List<InetAddress> LOOPBACK = List.of(InetAddress.getLoopbackAddress());
    /** A nanosecond clock that does not advance: the deadline of an exchange is never reached. */
    private static final LongSupplier FROZEN_NANOS = () -> 0L;

    private static @Nullable String rsa2048Jwk;
    private static @Nullable String rsa1024Jwk;
    private static @Nullable String ecP256Jwk;

    @BeforeAll
    static void generateKeys() throws Exception {
        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        RSAPublicKey rsa2048 = (RSAPublicKey) rsaGen.generateKeyPair().getPublic();
        rsa2048Jwk = jwkRsa("rsa-k1", rsa2048.getModulus(), rsa2048.getPublicExponent());

        rsaGen.initialize(1024);
        RSAPublicKey rsa1024 = (RSAPublicKey) rsaGen.generateKeyPair().getPublic();
        rsa1024Jwk = jwkRsa("rsa-weak", rsa1024.getModulus(), rsa1024.getPublicExponent());

        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecPair = ecGen.generateKeyPair();
        ECPublicKey ecPub = (ECPublicKey) ecPair.getPublic();
        ecP256Jwk = "{\"kty\":\"EC\",\"crv\":\"P-256\",\"kid\":\"ec-k1\",\"alg\":\"ES256\",\"x\":\""
                + encodeUnsigned(ecPub.getW().getAffineX()) + "\",\"y\":\""
                + encodeUnsigned(ecPub.getW().getAffineY()) + "\"}";
    }

    private static String jwkRsa(String kid, BigInteger mod, BigInteger exp) {
        return "{\"kty\":\"RSA\",\"kid\":\"" + kid + "\",\"alg\":\"RS256\",\"use\":\"sig\",\"n\":\""
                + encodeUnsigned(mod) + "\",\"e\":\"" + encodeUnsigned(exp) + "\"}";
    }

    private static String encodeUnsigned(BigInteger value) {
        byte[] raw = value.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            byte[] stripped = new byte[raw.length - 1];
            System.arraycopy(raw, 1, stripped, 0, stripped.length);
            return B64.encodeToString(stripped);
        }
        return B64.encodeToString(raw);
    }

    /** A transport that answers {@code discovery} for the discovery document and {@code jwks} for every other address. */
    private static OidcHttpTransport documents(String discovery, String jwks) {
        return (uri, _, _, _) -> new OidcHttpTransport.Response(200,
                uri.getPath().endsWith("openid-configuration") ? discovery : jwks, "");
    }

    private static OidcTrustRepository activeTrustRepo() {
        OidcTrustRepository repo = mock(OidcTrustRepository.class);
        when(repo.hasActivePolicyForIssuer(anyString())).thenReturn(true);
        return repo;
    }

    private static OidcHttpTransport.HostResolver publicDns() {
        return host -> new InetAddress[] { InetAddress.getByAddress(host, new byte[] { 93, (byte) 184, (byte) 216, 34 }) };
    }

    private static void assertRejected(ThrowableAssertCallable action) {
        assertThatThrownBy(action::call)
                .isInstanceOf(TrustException.class)
                .extracting(e -> ((TrustException) e).code())
                .isEqualTo(TrustCode.CI_OIDC_REJECTED);
    }

    @FunctionalInterface
    private interface ThrowableAssertCallable {
        void call();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1616")
    @Test
    @DisplayName("Rejects unregistered, blank, non-HTTPS, and malformed issuer/JWKS URIs")
    void rejectsInvalidIssuerAndJwksUris() {
        OidcTrustRepository repo = mock(OidcTrustRepository.class);
        when(repo.hasActivePolicyForIssuer("https://unknown.example")).thenReturn(false);
        when(repo.hasActivePolicyForIssuer(anyString())).thenAnswer(inv -> !"https://unknown.example".equals(inv.getArgument(0)));

        // the issuers are refused before a request: the transport would answer good documents
        Clock clock = Clock.fixed(START, ZoneOffset.UTC);
        String goodJwks = "{\"keys\":[" + rsa2048Jwk + "]}";
        OidcHttpTransport good = documents("{\"issuer\":\"https://idp.example\",\"jwks_uri\":\"https://idp.example/jwks\"}", goodJwks);
        AtomicInteger requests = new AtomicInteger();
        HttpOidcKeySource source = new HttpOidcKeySource(repo, JSON, clock, (uri, addresses, timeout, maxBytes) -> {
            requests.incrementAndGet();
            return good.get(uri, addresses, timeout, maxBytes);
        }, publicDns());

        assertRejected(() -> source.resolveKeys(null, "k1", false));
        assertRejected(() -> source.resolveKeys("   ", "k1", false));
        assertRejected(() -> source.resolveKeys("https://unknown.example", "k1", false));
        assertRejected(() -> source.resolveKeys("http://idp.example", "k1", false));
        assertThatThrownBy(() -> source.resolveKeys("https://[::bad", "k1", false))
                .isInstanceOf(TrustException.class)
                .hasCauseInstanceOf(java.net.URISyntaxException.class);
        assertRejected(() -> source.resolveKeys("https:///no-host", "k1", false));
        assertRejected(() -> source.resolveKeys("https://user:pass@idp.example", "k1", false));
        assertRejected(() -> source.resolveKeys("https://idp.example?q=1", "k1", false));
        assertRejected(() -> source.resolveKeys("https://idp.example#frag", "k1", false));
        assertThat(requests).as("requests made for an issuer that is refused").hasValue(0);
        assertThat(source.resolveKeys("https://idp.example", "k1", false)).as("the documents are good").hasSize(1);

        // the issuer is good and so are the keys: only the address of the keys is wrong
        for (String jwksUri : List.of("http://idp.example/jwks", "https://user:pass@idp.example/jwks",
                "https://idp.example/jwks?q=1", "https://idp.example/jwks#frag")) {
            HttpOidcKeySource wrongJwksUri = new HttpOidcKeySource(repo, JSON, clock,
                    documents("{\"issuer\":\"https://idp.example\",\"jwks_uri\":\"" + jwksUri + "\"}", goodJwks), publicDns());
            assertRejected(() -> wrongJwksUri.resolveKeys("https://idp.example", "k1", false));
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-6016")
    @Test
    @DisplayName("Enforces SSRF IP filtering for IPv4 private/CGNAT/link-local/reserved, IPv6 ULA, and IPv4-mapped IPv6")
    void enforcesSsrfAddressFiltering() throws UnknownHostException {
        // Public addresses allowed
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { 8, 8, 8, 8 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { 100, 63, (byte) 255, (byte) 255 })))
                .isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { 100, (byte) 128, 0, 1 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 169, (byte) 253, 1, 1 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 172, 15, 0, 1 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 172, 32, 0, 1 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 192, (byte) 167, 1, 1 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 192, 0, 1, 1 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 198, 17, 0, 1 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 198, 20, 0, 1 }))).isFalse();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName("2606:4700:4700::1111"))).isFalse();

        // Non-public IPv4 blocked
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { 0, 0, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { 10, 0, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { 100, 64, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(
                new byte[] { (byte) 169, (byte) 254, (byte) 169, (byte) 254 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 172, 16, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 192, (byte) 168, 1, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 192, 0, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 198, 18, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 198, 19, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 224, 0, 0, 1 }))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByAddress(new byte[] { (byte) 240, 0, 0, 1 }))).isTrue();

        // Non-public IPv6 (any-local, loopback, link-local, multicast, ULA fc00::/7)
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName("::"))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName("::1"))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName("fe80::1"))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName("ff02::1"))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName("fc00::1"))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName("fd12:3456:789a::1"))).isTrue();

        // IPv4-mapped IPv6 preserved as 16-byte Inet6Address (covers every isNonPublicIpv4 range directly)
        byte[] mappedZero = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 0, 0, 0, 1 };
        byte[] mappedPrivate = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 10, 0, 0, 1 };
        byte[] mappedLoopback = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 127, 0, 0, 1 };
        byte[] mappedLinkLocal = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, (byte) 169, (byte) 254, 1, 1 };
        byte[] mappedRfc1918B = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, (byte) 172, 16, 0, 1 };
        byte[] mappedRfc1918C = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, (byte) 192, (byte) 168, 1, 1 };
        byte[] mappedPublic = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, (byte) 0xFF, 8, 8, 8, 8 };
        byte[] mappedAlmost1 = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xFF, 0x00, 10, 0, 0, 1 };
        byte[] mappedAlmost2 = new byte[] { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x00, (byte) 0xFF, 10, 0, 0, 1 };
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("zero", mappedZero, -1))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("priv", mappedPrivate, -1))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("loop", mappedLoopback, -1))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("ll", mappedLinkLocal, -1))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("b", mappedRfc1918B, -1))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("c", mappedRfc1918C, -1))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("pub", mappedPublic, -1))).isFalse();
        // almost mapped is not mapped: these carry no IPv4 and lie outside global unicast (2000::/3), so they are not public
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("a1", mappedAlmost1, -1))).isTrue();
        assertThat(HttpOidcKeySource.isNonPublicAddress(Inet6Address.getByAddress("a2", mappedAlmost2, -1))).isTrue();

        // only global unicast IPv6 is public: the IPv4 an IPv6 block carries, and every reserved block, are not reached
        for (String reserved : List.of("64:ff9b::a00:1", "64:ff9b::808:808", "64:ff9b:1::1", "::808:808", "::a00:1",
                "2002:a00:1::1", "2002:7f00:1::", "2001::1", "2001:0:4136:e378::1", "2001:db8::1", "2001:10::1",
                "3fff::1", "100::1", "5f00::1", "4000::1", "e000::1")) {
            assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName(reserved))).as(reserved).isTrue();
        }
        for (String global : List.of("2001:4860:4860::8888", "2002:808:808::1", "2a00:1450:4001::1", "3ffe::1")) {
            assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName(global))).as(global).isFalse();
        }
        // the IPv4 blocks of documentation and the 6to4 relay
        for (String reserved : List.of("192.0.2.1", "198.51.100.1", "203.0.113.1", "192.88.99.1")) {
            assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName(reserved))).as(reserved).isTrue();
        }
        for (String global : List.of("192.0.3.1", "198.51.101.1", "203.0.114.1", "192.88.98.1")) {
            assertThat(HttpOidcKeySource.isNonPublicAddress(InetAddress.getByName(global))).as(global).isFalse();
        }

        // DNS failures: UnknownHostException, empty array, and private address rejected unless allowPrivateJwks
        OidcTrustRepository repo = activeTrustRepo();
        OidcHttpTransport okTransport = documents(
                "{\"issuer\":\"https://priv.example\",\"jwks_uri\":\"https://priv.example/jwks\"}",
                "{\"keys\":[" + rsa2048Jwk + "]}");

        HttpOidcKeySource unknownHost = new HttpOidcKeySource(repo, JSON, Clock.fixed(START, ZoneOffset.UTC),
                okTransport, host -> {
                    throw new UnknownHostException(host);
                });
        assertThatThrownBy(() -> unknownHost.resolveKeys("https://priv.example", "rsa-k1", false))
                .isInstanceOf(TrustException.class)
                .hasCauseInstanceOf(UnknownHostException.class);

        HttpOidcKeySource emptyDns = new HttpOidcKeySource(repo, JSON, Clock.fixed(START, ZoneOffset.UTC),
                okTransport, _ -> new InetAddress[0]);
        assertRejected(() -> emptyDns.resolveKeys("https://priv.example", "rsa-k1", false));

        HttpOidcKeySource privateDns = new HttpOidcKeySource(repo, JSON, Clock.fixed(START, ZoneOffset.UTC),
                okTransport, _ -> new InetAddress[] { InetAddress.getByAddress(new byte[] { 10, 1, 2, 3 }) });
        assertRejected(() -> privateDns.resolveKeys("https://priv.example", "rsa-k1", false));
        // Explicitly opting into allowPrivateJwks succeeds
        assertThat(privateDns.resolveKeys("https://priv.example", "rsa-k1", true)).hasSize(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1618")
    @Test
    @DisplayName("Validates discovery document, exact jwks_uri host/port, transport errors, and JWK filtering")
    void validatesDiscoveryJwksAndTransportFailures() {
        OidcTrustRepository repo = activeTrustRepo();
        Clock clock = Clock.fixed(START, ZoneOffset.UTC);

        String goodDiscovery = "{\"issuer\":\"https://idp.example\",\"jwks_uri\":\"https://idp.example/jwks\"}";
        String goodJwks = "{\"keys\":[" + rsa2048Jwk + "]}";

        // Transport answering non-200 with good documents, null body, blank body, IOException, InterruptedException
        assertRejected(() -> new HttpOidcKeySource(repo, JSON, clock, (uri, _, _, _) -> new OidcHttpTransport.Response(302,
                uri.getPath().endsWith("openid-configuration") ? goodDiscovery : goodJwks, ""), publicDns())
                .resolveKeys("https://idp.example", "k1", false));
        assertRejected(() -> new HttpOidcKeySource(repo, JSON, clock,
                (_, _, _, _) -> new OidcHttpTransport.Response(200, null, ""), publicDns())
                .resolveKeys("https://idp.example", "k1", false));
        assertRejected(() -> new HttpOidcKeySource(repo, JSON, clock,
                (_, _, _, _) -> new OidcHttpTransport.Response(200, "   ", ""), publicDns())
                .resolveKeys("https://idp.example", "k1", false));
        assertThatThrownBy(() -> new HttpOidcKeySource(repo, JSON, clock, (_, _, _, _) -> {
            throw new IOException("connection reset");
        }, publicDns()).resolveKeys("https://idp.example", "k1", false))
                .isInstanceOf(TrustException.class)
                .hasCauseInstanceOf(IOException.class);
        try {
            assertThatThrownBy(() -> new HttpOidcKeySource(repo, JSON, clock, (_, _, _, _) -> {
                throw new InterruptedException("cancelled");
            }, publicDns()).resolveKeys("https://idp.example", "k1", false))
                    .isInstanceOf(TrustException.class)
                    .hasCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            if (Thread.currentThread().isInterrupted()) {
                assertThat(Thread.interrupted()).isTrue(); // clear interrupt flag for subsequent assertions
            }
        }

        // Discovery JSON failures: malformed JSON preserves InfrastructureException cause
        assertThatThrownBy(() -> new HttpOidcKeySource(repo, JSON, clock,
                (_, _, _, _) -> new OidcHttpTransport.Response(200, "{not-json", ""), publicDns())
                .resolveKeys("https://idp.example", "k1", false))
                .isInstanceOf(TrustException.class)
                .hasCauseInstanceOf(org.veridger.domain.error.InfrastructureException.class);
        assertRejected(() -> new HttpOidcKeySource(repo, JSON, clock,
                (_, _, _, _) -> new OidcHttpTransport.Response(200, "null", ""), publicDns())
                .resolveKeys("https://idp.example", "k1", false));
        assertRejected(() -> new HttpOidcKeySource(repo, JSON, clock,
                (_, _, _, _) -> new OidcHttpTransport.Response(200, "{\"issuer\":\"https://idp.example\"}", ""), publicDns())
                .resolveKeys("https://idp.example", "k1", false));
        assertRejected(() -> new HttpOidcKeySource(repo, JSON, clock,
                (_, _, _, _) -> new OidcHttpTransport.Response(200, "{\"issuer\":\"https://idp.example\",\"jwks_uri\":\"   \"}", ""),
                        publicDns())
                .resolveKeys("https://idp.example", "k1", false));
        // the keys are good and only the discovery document is wrong: another, no or a blank issuer, another host, another port
        for (String wrong : List.of("{\"issuer\":\"https://other.example\",\"jwks_uri\":\"https://idp.example/jwks\"}",
                "{\"jwks_uri\":\"https://idp.example/jwks\"}",
                "{\"issuer\":\" \",\"jwks_uri\":\"https://idp.example/jwks\"}",
                "{\"issuer\":\"https://idp.example/\",\"jwks_uri\":\"https://idp.example/jwks\"}",
                "{\"issuer\":\"https://idp.example\",\"jwks_uri\":\"https://evil.example/jwks\"}",
                "{\"issuer\":\"https://idp.example\",\"jwks_uri\":\"https://idp.example:8443/jwks\"}")) {
            assertRejected(() -> new HttpOidcKeySource(repo, JSON, clock, documents(wrong, goodJwks), publicDns())
                    .resolveKeys("https://idp.example", "k1", false));
        }

        // JWKS document failures: null JSON, keys null, keys empty, only invalid/non-sig keys
        for (String badJwks : List.of("null", "{}", "{\"keys\":[]}",
                "{\"keys\":[null,{\"kty\":\"RSA\",\"use\":\"enc\"}," + rsa1024Jwk + ","
                        + "{\"kty\":\"RSA\",\"kid\":\"e1\",\"n\":\"" + encodeUnsigned(BigInteger.ONE.shiftLeft(2048))
                        + "\",\"e\":\"" + B64.encodeToString(new byte[] { 2 }) + "\"},"
                        + "{\"kty\":\"RSA\",\"kid\":\"bad-n\",\"n\":\"***\",\"e\":\"AQAB\"},"
                        + "{\"kty\":\"RSA\",\"kid\":\"no-e\",\"n\":\"abc\"},"
                        + "{\"kty\":\"EC\",\"crv\":\"P-384\",\"x\":\"a\",\"y\":\"b\"},"
                        + "{\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"a\"},"
                        + "{\"kty\":\"oct\",\"kid\":\"sym\"}]}")) {
            assertRejected(() -> new HttpOidcKeySource(repo, JSON, clock,
                    documents("{\"issuer\":\"https://idp.example/\",\"jwks_uri\":\"https://idp.example:443/jwks\"}", badJwks),
                    publicDns())
                    .resolveKeys("https://idp.example/", "k1", false));
        }

        // Valid mixed JWKS parses RSA-2048 and EC P-256 while skipping invalid entries, supports trailing slash + :443 port
        OidcHttpTransport mixed = documents("{\"issuer\":\"https://idp.example:443/\",\"jwks_uri\":\"https://IDP.EXAMPLE:443/jwks\"}",
                "{\"keys\":[null,{\"kty\":\"RSA\",\"use\":\"enc\"}," + rsa1024Jwk + "," + rsa2048Jwk + "," + ecP256Jwk + "]}");
        assertThat(new HttpOidcKeySource(repo, JSON, clock, mixed, publicDns())
                .resolveKeys("https://idp.example:443/", "rsa-k1", false))
                .extracting(OidcKeySource.VerificationKey::kid).containsExactly("rsa-k1", "ec-k1");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1617")
    @Test
    @DisplayName("Applies Cache-Control TTLs, kid-miss 30s cooldown, blank-kid hits, and 256-issuer cache bound")
    void enforcesCacheTtlKidMissCooldownAndCacheEviction() {
        OidcTrustRepository repo = activeTrustRepo();
        TestClock clock = new TestClock(START);
        AtomicInteger jwksFetches = new AtomicInteger();
        AtomicReference<@Nullable String> cacheControl = new AtomicReference<>("public, max-age=120");

        OidcHttpTransport transport = (uri, _, _, _) -> {
            String host = uri.getHost();
            if (uri.getPath().endsWith("openid-configuration")) {
                return new OidcHttpTransport.Response(200,
                        "{\"issuer\":\"https://" + host + "\",\"jwks_uri\":\"https://" + host + "/jwks\"}", "");
            }
            jwksFetches.incrementAndGet();
            return new OidcHttpTransport.Response(200, "{\"keys\":[" + rsa2048Jwk + "]}", cacheControl.get());
        };
        HttpOidcKeySource source = new HttpOidcKeySource(repo, JSON, clock, transport, publicDns());

        // Initial fetch + cache hit for matching kid + cache hit for null/blank kid
        assertThat(source.resolveKeys("https://c1.example", "rsa-k1", false)).hasSize(1);
        assertThat(source.resolveKeys("https://c1.example", "rsa-k1", false)).hasSize(1);
        assertThat(source.resolveKeys("https://c1.example", null, false)).hasSize(1);
        assertThat(source.resolveKeys("https://c1.example", "   ", false)).hasSize(1);
        assertThat(jwksFetches.get()).isEqualTo(1);

        // Missing kid within 30s cooldown does NOT refetch
        clock.advance(Duration.ofSeconds(10));
        source.resolveKeys("https://c1.example", "missing-kid", false);
        assertThat(jwksFetches.get()).isEqualTo(1);

        // Missing kid AFTER 30s cooldown triggers refresh
        clock.advance(Duration.ofSeconds(25));
        source.resolveKeys("https://c1.example", "missing-kid", false);
        assertThat(jwksFetches.get()).isEqualTo(2);

        // Test every Cache-Control variant (no-store, no-cache, max-age=0, bad max-age, no max-age, null)
        for (String cc : new @Nullable String[] { null, "  ", "no-store", "no-cache", "max-age=0", "max-age=abc", "must-revalidate" }) {
            cacheControl.set(cc);
            int before = jwksFetches.get();
            source.resolveKeys("https://cc-" + before + ".example", "rsa-k1", false);
            assertThat(jwksFetches.get()).isEqualTo(before + 1);
            // Advance 61s: no-store / no-cache / max-age=0 expire at 60s, while MAX_CACHE_TTL entries stay cached
            clock.advance(Duration.ofSeconds(61));
            source.resolveKeys("https://cc-" + before + ".example", "rsa-k1", false);
            boolean shortLived = "no-store".equals(cc) || "no-cache".equals(cc) || "max-age=0".equals(cc);
            assertThat(jwksFetches.get()).isEqualTo(shortLived ? before + 2 : before + 1);
        }

        // Fill cache past MAX_CACHED_ISSUERS (256): only the issuer fetched longest ago leaves, the others keep their keys
        cacheControl.set("max-age=3600");
        HttpOidcKeySource bounded = new HttpOidcKeySource(repo, JSON, clock, transport, publicDns());
        for (int i = 0; i < 257; i++) {
            clock.advance(Duration.ofSeconds(1));
            bounded.resolveKeys("https://iss-" + i + ".example", "rsa-k1", false);
        }
        int beforeEvictedRefetch = jwksFetches.get();
        // iss-1 to iss-256 are still cached; iss-0 left when the 257th issuer arrived, so resolving iss-0 refetches
        for (int i = 1; i < 257; i++) {
            bounded.resolveKeys("https://iss-" + i + ".example", "rsa-k1", false);
        }
        assertThat(jwksFetches.get()).isEqualTo(beforeEvictedRefetch);
        bounded.resolveKeys("https://iss-0.example", "rsa-k1", false);
        assertThat(jwksFetches.get()).isEqualTo(beforeEvictedRefetch + 1);

        // a full cache keeps the cooldown of a missing kid of the issuers that stay
        clock.advance(Duration.ofSeconds(5));
        bounded.resolveKeys("https://iss-256.example", "rotated-kid", false);
        assertThat(jwksFetches.get()).as("iss-256 was fetched within the cooldown").isEqualTo(beforeEvictedRefetch + 1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7632")
    @Test
    @DisplayName("calls that miss the keys of one issuer at once fetch them once: the others wait for that answer")
    void concurrentMissesOfOneIssuerFetchOnce() throws Exception {
        AtomicInteger jwksFetches = new AtomicInteger();
        java.util.concurrent.CountDownLatch inFetch = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        OidcHttpTransport transport = (uri, _, _, _) -> {
            if (uri.getPath().endsWith("openid-configuration")) {
                return new OidcHttpTransport.Response(200,
                        "{\"issuer\":\"https://one.example\",\"jwks_uri\":\"https://one.example/jwks\"}", "");
            }
            jwksFetches.incrementAndGet();
            inFetch.countDown();
            try {
                release.await();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return new OidcHttpTransport.Response(200, "{\"keys\":[" + rsa2048Jwk + "]}", "max-age=3600");
        };
        HttpOidcKeySource source = new HttpOidcKeySource(activeTrustRepo(), JSON, Clock.fixed(START, ZoneOffset.UTC),
                transport, publicDns());
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            List<java.util.concurrent.Future<List<OidcKeySource.VerificationKey>>> calls = new java.util.ArrayList<>();
            java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(7);
            calls.add(pool.submit(() -> source.resolveKeys("https://one.example", "rsa-k1", false)));
            inFetch.await();
            List<Thread> workers = new java.util.ArrayList<>();
            for (int i = 0; i < 7; i++) {
                var call = new java.util.concurrent.FutureTask<>(() -> {
                    started.countDown();
                    return source.resolveKeys("https://one.example", "rsa-k1", false);
                });
                calls.add(call);
                workers.add(Thread.ofPlatform().daemon().start(call));
            }
            // Wait deterministically until all 7 callers are parked on the single-flight lock while the first fetch is held.
            started.await();
            long waitDeadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (workers.stream().anyMatch(w -> w.getState() != Thread.State.BLOCKED)) {
                if (System.nanoTime() - waitDeadline > 0) {
                    throw new AssertionError("expected all 7 concurrent callers to block on the single-flight lock");
                }
                Thread.onSpinWait();
            }
            release.countDown();
            for (var call : calls) {
                assertThat(call.get()).hasSize(1);
            }
            for (Thread worker : workers) {
                worker.join(Waits.STUCK.toMillis());
            }
        }
        assertThat(jwksFetches.get()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-1615")
    @Test
    @DisplayName("defaultTransport never follows redirects, returns empty body on non-200, and enforces maxBytes cap; it does not read "
            + "the rest of an answer that it refuses")
    void defaultTransportEnforcesNoRedirectAndResponseSizeCap() throws Exception {
        AtomicInteger redirectTargetHits = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/ok", ex -> {
            byte[] body = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Cache-Control", "max-age=300");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/redirect", ex -> {
            ex.getResponseHeaders().add("Location", "/target");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/target", ex -> {
            redirectTargetHits.incrementAndGet();
            byte[] body = "secret".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/exact", ex -> {
            byte[] body = "A".repeat(128).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.createContext("/huge", ex -> {
            byte[] body = "B".repeat(200).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        // more than the buffers of the two ends hold: the issuer can send all of it only to a client that reads all of it
        BlockingQueue<Boolean> sentAll = new LinkedBlockingQueue<>();
        for (int status : List.of(200, 500)) {
            server.createContext("/endless-" + status, ex -> {
                boolean sent = false;
                try (OutputStream out = ex.getResponseBody()) {
                    ex.sendResponseHeaders(status, 0);
                    for (int mebibyte = 0; mebibyte < 64; mebibyte++) {
                        out.write(new byte[1 << 20]);
                    }
                    sent = true;
                } finally {
                    sentAll.add(sent);
                }
            });
        }
        server.start();
        try {
            int port = server.getAddress().getPort();
            // the time limit of the exchange is not the subject here (readBounded's own test covers it with a fake clock): a
            // clock that does not advance keeps a loaded machine from failing the request at its deadline
            OidcHttpTransport transport = new PinnedOidcTransport(FROZEN_NANOS, new PinnedHttpClients(SSLContexts::createDefault));

            OidcHttpTransport.Response ok = transport.get(URI.create("http://127.0.0.1:" + port + "/ok"), LOOPBACK,
                    Waits.STUCK, 1024);
            assertThat(ok.statusCode()).isEqualTo(200);
            assertThat(ok.body()).isEqualTo("{\"keys\":[]}");
            assertThat(ok.cacheControl()).isEqualTo("max-age=300");

            OidcHttpTransport.Response redir = transport.get(URI.create("http://127.0.0.1:" + port + "/redirect"), LOOPBACK,
                    Waits.STUCK, 1024);
            assertThat(redir.statusCode()).isEqualTo(302);
            assertThat(redir.body()).isEmpty();
            assertThat(redirectTargetHits.get()).isZero();

            OidcHttpTransport.Response exact = transport.get(URI.create("http://127.0.0.1:" + port + "/exact"), LOOPBACK,
                    Waits.STUCK, 128);
            assertThat(exact.statusCode()).isEqualTo(200);
            assertThat(exact.body()).hasSize(128);

            assertThatThrownBy(() -> transport.get(URI.create("http://127.0.0.1:" + port + "/huge"), LOOPBACK,
                    Waits.STUCK, 128))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("exceeded 128 bytes");

            assertThatThrownBy(() -> transport.get(URI.create("http://127.0.0.1:" + port + "/endless-200"), LOOPBACK,
                    Waits.STUCK, 128))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("exceeded 128 bytes");
            assertThat(sentAll.take()).as("the rest of a body that is too large is read").isFalse();
            assertThat(transport.get(URI.create("http://127.0.0.1:" + port + "/endless-500"), LOOPBACK,
                    Waits.STUCK, 128).statusCode()).isEqualTo(500);
            assertThat(sentAll.take()).as("the body of a refusal is read").isFalse();
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7633")
    @Test
    @DisplayName("a fetch that fails leaves nothing behind: no lock and no keys are kept")
    void failedFetchesLeaveNoLock() {
        HttpOidcKeySource source = new HttpOidcKeySource(activeTrustRepo(), JSON, Clock.fixed(START, ZoneOffset.UTC),
                (_, _, _, _) -> {
                    throw new IOException("connection reset");
                }, publicDns());

        assertRejected(() -> source.resolveKeys("https://down.example", "rsa-k1", false));

        assertThat(source.fetchesInProgress()).isZero();
        assertThat(source.cachedIssuers()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7634")
    @Test
    @DisplayName("issuers fetched at once do not share the last free place: the cache never holds more than 256 issuers")
    void concurrentFetchesKeepTheCacheBound() throws Exception {
        int callers = 32;
        java.util.concurrent.CyclicBarrier together = new java.util.concurrent.CyclicBarrier(callers);
        java.util.concurrent.atomic.AtomicBoolean meet = new java.util.concurrent.atomic.AtomicBoolean();
        OidcHttpTransport transport = (uri, _, _, _) -> {
            String host = uri.getHost();
            if (uri.getPath().endsWith("openid-configuration")) {
                return new OidcHttpTransport.Response(200,
                        "{\"issuer\":\"https://" + host + "\",\"jwks_uri\":\"https://" + host + "/jwks\"}", "");
            }
            if (meet.get()) {
                try {
                    together.await(Waits.STUCK.toSeconds(), java.util.concurrent.TimeUnit.SECONDS);
                } catch (java.util.concurrent.BrokenBarrierException | java.util.concurrent.TimeoutException alone) {
                    throw new IOException(alone);
                }
            }
            return new OidcHttpTransport.Response(200, "{\"keys\":[" + rsa2048Jwk + "]}", "max-age=3600");
        };
        HttpOidcKeySource source = new HttpOidcKeySource(activeTrustRepo(), JSON, Clock.fixed(START, ZoneOffset.UTC),
                transport, publicDns());
        for (int i = 0; i < 255; i++) {
            source.resolveKeys("https://kept-" + i + ".example", "rsa-k1", false);
        }
        meet.set(true);

        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(callers)) {
            List<java.util.concurrent.Future<List<OidcKeySource.VerificationKey>>> calls = new java.util.ArrayList<>();
            for (int i = 0; i < callers; i++) {
                String issuer = "https://new-" + i + ".example";
                calls.add(pool.submit(() -> source.resolveKeys(issuer, "rsa-k1", false)));
            }
            for (var call : calls) {
                assertThat(call.get()).hasSize(1);
            }
        }

        assertThat(source.cachedIssuers()).isEqualTo(256);
        assertThat(source.fetchesInProgress()).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7635")
    @Test
    @DisplayName("defaultTransport refuses a body that is not UTF-8 instead of replacing its bytes")
    void defaultTransportRefusesABodyThatIsNotUtf8() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/keys", ex -> {
            byte[] body = "{\"issuer\":\"é\"}".getBytes(StandardCharsets.ISO_8859_1);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            URI keys = URI.create("http://issuer.invalid:" + server.getAddress().getPort() + "/keys");
            assertThatThrownBy(() -> new PinnedOidcTransport(FROZEN_NANOS, new PinnedHttpClients(SSLContexts::createDefault))
                    .get(keys, LOOPBACK, Waits.STUCK, 1024))
                    .isInstanceOf(java.nio.charset.CharacterCodingException.class);
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7636")
    @Test
    @DisplayName("defaultTransport connects to the addresses it is given and never looks the host up again: a name that no DNS "
            + "answers reaches the server at the given address, with the name as its Host")
    void defaultTransportConnectsToTheGivenAddressesOnly() throws Exception {
        AtomicReference<@Nullable String> hostHeader = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/keys", ex -> {
            hostHeader.set(ex.getRequestHeaders().getFirst("Host"));
            byte[] body = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            int port = server.getAddress().getPort();
            // .invalid is reserved (RFC 2606): no resolver answers it, so only the given address can be the server reached
            OidcHttpTransport.Response answer = new PinnedOidcTransport(FROZEN_NANOS, new PinnedHttpClients(SSLContexts::createDefault)).get(
                    URI.create("http://issuer.invalid:" + port + "/keys"), LOOPBACK, Waits.STUCK, 1024);

            assertThat(answer.statusCode()).isEqualTo(200);
            assertThat(answer.body()).isEqualTo("{\"keys\":[]}");
            assertThat(hostHeader.get()).isEqualTo("issuer.invalid:" + port);
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7637")
    @Test
    @DisplayName("the time limit of defaultTransport is the time of the exchange with the issuer: a client that takes longer than the "
            + "limit to build still reads the answer")
    void theTimeLimitStartsOnceTheClientIsBuilt() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/keys", ex -> {
            byte[] body = "{\"keys\":[]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        try {
            Duration limit = Duration.ofSeconds(5);
            AtomicLong nanos = new AtomicLong();
            // building the client takes twice the limit on the clock of the transport
            OidcClientFactory slowBuild = (uri, addresses, timeout) -> {
                nanos.addAndGet(2 * limit.toNanos());
                return new PinnedHttpClients(SSLContexts::createDefault).client(uri, addresses, timeout);
            };
            OidcHttpTransport.Response answer = new PinnedOidcTransport(nanos::get, slowBuild).get(
                    URI.create("http://issuer.invalid:" + server.getAddress().getPort() + "/keys"), LOOPBACK, limit, 1024);

            assertThat(answer.statusCode()).isEqualTo(200);
            assertThat(answer.body()).isEqualTo("{\"keys\":[]}");
        } finally {
            server.stop(0);
        }
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7638")
    @Test
    @DisplayName("the pinned resolver answers only the host of its request, with the checked addresses, and refuses every other name")
    void pinnedResolverAnswersOnlyItsHost() throws Exception {
        HttpOidcKeySource.PinnedAddresses pinned = new HttpOidcKeySource.PinnedAddresses("idp.example.test", LOOPBACK);

        assertThat(pinned.resolve("IDP.example.test")).containsExactly(InetAddress.getLoopbackAddress());
        assertThatThrownBy(() -> pinned.resolve("other.example.test")).isInstanceOf(UnknownHostException.class)
                .hasMessage("other.example.test");
        assertThatThrownBy(() -> new HttpOidcKeySource.PinnedAddresses("idp.example.test", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no address to connect to");
    }

    /** A body that hands out 10 bytes per read and moves {@code clock} on by {@code step} nanoseconds each time. */
    private static InputStream slowBody(byte[] body, AtomicLong clock, long step) {
        return new ByteArrayInputStream(body) {
            @Override
            public synchronized int read(byte[] b, int off, int len) {
                clock.addAndGet(step);
                return super.read(b, off, Math.min(len, 10));
            }
        };
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7639")
    @Test
    @DisplayName("the body is read whole while it ends before the deadline, and refused as soon as a read lands past it")
    void theBodyIsBoundedByTheDeadline() throws Exception {
        byte[] body = "C".repeat(40).getBytes(StandardCharsets.UTF_8);

        AtomicLong fast = new AtomicLong();
        assertThat(HttpOidcKeySource.readBounded(slowBody(body, fast, 10), 1024, 1_000, fast::get)).isEqualTo(body);

        AtomicLong slow = new AtomicLong();
        assertThatThrownBy(() -> HttpOidcKeySource.readBounded(slowBody(body, slow, 400), 1024, 1_000, slow::get))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("did not end within its time limit");
        assertThat(slow.get()).isEqualTo(1_200);
    }
}
