// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URI;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic stub tests proving every SSRF, redirect, cross-host, private-IP, size-cap, cache-TTL, and kid-miss
 * cooldown protection of {@link HttpOidcKeySource} without real network traffic.
 */
class HttpOidcKeySourceTest {

    private static final String ISSUER = "https://idp.example.test";
    private static final String DISCOVERY_URI = ISSUER + "/.well-known/openid-configuration";
    private static final String JWKS_URI = ISSUER + "/.well-known/jwks.json";
    private static final LedgerJson JSON = new LedgerJson(JsonMapper.builder().build());

    private static final class MutableClock extends Clock {
        private Instant current;

        MutableClock(Instant start) {
            this.current = start;
        }

        void advance(Duration delta) {
            this.current = this.current.plus(delta);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    @Test
    @DisplayName("unregistered issuer makes zero outbound HTTP requests and is rejected")
    void unregisteredIssuerMakesZeroOutboundCalls() {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer(ISSUER)).thenReturn(false);
        AtomicInteger calls = new AtomicInteger();
        HttpOidcKeySource source = new HttpOidcKeySource(trusts, JSON, Clock.systemUTC(),
                (uri, _, timeout, maxBytes) -> {
                    calls.incrementAndGet();
                    return new OidcHttpTransport.Response(200, "{}", "");
                },
                host -> new InetAddress[] {InetAddress.getByAddress(new byte[] {(byte) 93, (byte) 184, (byte) 216, (byte) 34})});

        assertThatThrownBy(() -> source.resolveKeys(ISSUER, "k1", false))
                .isInstanceOf(TrustException.class)
                .extracting(e -> ((TrustException) e).code())
                .isEqualTo(TrustCode.CI_OIDC_REJECTED);
        assertThat(calls.get()).isZero();
    }

    @Test
    @DisplayName("blocks non-https issuer, 3xx redirects, cross-host jwks_uri, and IO/size failures")
    void blocksHttpsViolationsRedirectsCrossHostAndIoErrors() {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer("http://idp.example.test")).thenReturn(true);
        when(trusts.hasActivePolicyForIssuer(ISSUER)).thenReturn(true);
        OidcHttpTransport.HostResolver publicDns = host -> new InetAddress[] {
                InetAddress.getByAddress(new byte[] {(byte) 93, (byte) 184, (byte) 216, (byte) 34})};

        // 1. Plain http issuer
        HttpOidcKeySource httpSource = new HttpOidcKeySource(trusts, JSON, Clock.systemUTC(),
                (uri, _, t, m) -> new OidcHttpTransport.Response(200, "{}", ""), publicDns);
        assertRejected(() -> httpSource.resolveKeys("http://idp.example.test", "k1", false));

        // 2. Redirect (302) rejected
        HttpOidcKeySource redirectSource = new HttpOidcKeySource(trusts, JSON, Clock.systemUTC(),
                (uri, _, t, m) -> new OidcHttpTransport.Response(302, "", ""), publicDns);
        assertRejected(() -> redirectSource.resolveKeys(ISSUER, "k1", false));

        // 3. Cross-host jwks_uri rejected
        HttpOidcKeySource crossHost = new HttpOidcKeySource(trusts, JSON, Clock.systemUTC(),
                (uri, _, t, m) -> new OidcHttpTransport.Response(200,
                        "{\"issuer\":\"" + ISSUER + "\",\"jwks_uri\":\"https://other.example.test/jwks.json\"}", ""),
                publicDns);
        assertRejected(() -> crossHost.resolveKeys(ISSUER, "k1", false));

        // 4. Oversized / IO exception rejected
        HttpOidcKeySource ioError = new HttpOidcKeySource(trusts, JSON, Clock.systemUTC(),
                (uri, _, t, m) -> {
                    throw new IOException("response exceeded cap");
                }, publicDns);
        assertRejected(() -> ioError.resolveKeys(ISSUER, "k1", false));
    }

    @Test
    @DisplayName("blocks loopback, link-local, RFC1918, CGNAT, ULA, and IPv4-mapped loopback unless policy explicitly allows private JWKS")
    void blocksPrivateAddressesUnlessExplicitlyAllowed() throws Exception {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer(ISSUER)).thenReturn(true);
        String jwksJson = rsaAndEcJwks("k-rsa", "k-ec");
        OidcHttpTransport okTransport = stubTransport(jwksJson, "max-age=600");

        List<byte[]> blockedAddresses = List.of(
                new byte[] {127, 0, 0, 1},
                new byte[] {10, 0, 0, 5},
                new byte[] {(byte) 172, 16, 0, 1},
                new byte[] {(byte) 192, (byte) 168, 1, 10},
                new byte[] {(byte) 169, (byte) 254, (byte) 169, (byte) 254},
                new byte[] {100, 64, 0, 1},
                new byte[] {0, 0, 0, 0},
                new byte[] {(byte) 0xfd, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1},
                new byte[] {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, 127, 0, 0, 1});
        for (byte[] addr : blockedAddresses) {
            InetAddress resolved = InetAddress.getByAddress(addr);
            assertThat(HttpOidcKeySource.isNonPublicAddress(resolved)).isTrue();
            HttpOidcKeySource source = new HttpOidcKeySource(trusts, JSON, Clock.systemUTC(), okTransport,
                    host -> new InetAddress[] {resolved});
            assertRejected(() -> source.resolveKeys(ISSUER, "k-rsa", false));
        }

        // Explicitly allowed on policy -> succeeds even for loopback
        InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        HttpOidcKeySource privateAllowed = new HttpOidcKeySource(trusts, JSON, Clock.systemUTC(), okTransport,
                host -> new InetAddress[] {loopback});
        List<OidcKeySource.VerificationKey> keys = privateAllowed.resolveKeys(ISSUER, "k-rsa", true);
        assertThat(keys).hasSize(2);

        // A policy that disallows private JWKS must NOT reuse cached keys fetched with allowPrivateJwks=true
        assertRejected(() -> privateAllowed.resolveKeys(ISSUER, "k-rsa", false));
    }

    @Test
    @DisplayName("caches keys up to 1 hour and rate-limits kid-miss refreshes by cooldown")
    void cachesKeysAndRateLimitsKidMissRefresh() throws Exception {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer(ISSUER)).thenReturn(true);
        MutableClock clock = new MutableClock(Instant.parse("2026-12-13T00:00:00Z"));
        AtomicInteger jwksFetches = new AtomicInteger();
        AtomicReference<String> currentJwks = new AtomicReference<>(rsaAndEcJwks("k-1", "k-ec-1"));

        OidcHttpTransport transport = (uri, _, timeout, maxBytes) -> {
            if (DISCOVERY_URI.equals(uri.toString())) {
                return new OidcHttpTransport.Response(200,
                        "{\"issuer\":\"" + ISSUER + "\",\"jwks_uri\":\"" + JWKS_URI + "\"}", "");
            }
            if (JWKS_URI.equals(uri.toString())) {
                jwksFetches.incrementAndGet();
                return new OidcHttpTransport.Response(200, currentJwks.get(), "max-age=86400");
            }
            return new OidcHttpTransport.Response(404, "", "");
        };
        OidcHttpTransport.HostResolver publicDns = host -> new InetAddress[] {
                InetAddress.getByAddress(new byte[] {(byte) 93, (byte) 184, (byte) 216, (byte) 34})};
        HttpOidcKeySource source = new HttpOidcKeySource(trusts, JSON, clock, transport, publicDns);

        assertThat(source.resolveKeys(ISSUER, "k-1", false)).hasSize(2);
        assertThat(jwksFetches.get()).isEqualTo(1);

        // Cache hit for known kid -> no fetch
        clock.advance(Duration.ofSeconds(10));
        assertThat(source.resolveKeys(ISSUER, "k-1", false)).hasSize(2);
        assertThat(jwksFetches.get()).isEqualTo(1);

        // Unknown kid within 30s cooldown -> suppressed (no fetch)
        assertThat(source.resolveKeys(ISSUER, "k-2", false)).hasSize(2);
        assertThat(jwksFetches.get()).isEqualTo(1);

        // Unknown kid after 30s cooldown -> triggers refresh and picks up rotated key
        currentJwks.set(rsaAndEcJwks("k-2", "k-ec-2"));
        clock.advance(Duration.ofSeconds(25));
        List<OidcKeySource.VerificationKey> rotated = source.resolveKeys(ISSUER, "k-2", false);
        assertThat(jwksFetches.get()).isEqualTo(2);
        assertThat(rotated).extracting(OidcKeySource.VerificationKey::kid).containsExactly("k-2", "k-ec-2");

        // Cache-Control max-age=86400 is clamped to 1 hour max
        clock.advance(Duration.ofMinutes(61));
        source.resolveKeys(ISSUER, "k-2", false);
        assertThat(jwksFetches.get()).isEqualTo(3);
    }

    @Test
    @DisplayName("the host is looked up once per refresh and both requests go to the checked addresses: a DNS that answers a "
            + "public address first and a private one after (rebinding) never steers a request to the private one")
    void bothRequestsGoToTheCheckedAddressesOnly() throws Exception {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer(ISSUER)).thenReturn(true);
        InetAddress publicAddress = InetAddress.getByAddress(new byte[] {(byte) 93, (byte) 184, (byte) 216, (byte) 34});
        InetAddress privateAddress = InetAddress.getByAddress(new byte[] {10, 0, 0, 7});
        AtomicInteger lookups = new AtomicInteger();
        OidcHttpTransport.HostResolver rebinding = host -> new InetAddress[] {
                lookups.getAndIncrement() == 0 ? publicAddress : privateAddress};
        List<List<InetAddress>> targets = new ArrayList<>();
        OidcHttpTransport stub = stubTransport(rsaAndEcJwks("k-1", "k-ec-1"), "");
        OidcHttpTransport recording = (uri, addresses, timeout, maxBytes) -> {
            targets.add(addresses);
            return stub.get(uri, addresses, timeout, maxBytes);
        };
        HttpOidcKeySource source = new HttpOidcKeySource(trusts, JSON, Clock.systemUTC(), recording, rebinding);

        assertThat(source.resolveKeys(ISSUER, "k-1", false)).hasSize(2);
        assertThat(lookups.get()).as("one lookup for the discovery and the JWKS request").isEqualTo(1);
        assertThat(targets).as("the discovery and the JWKS request").containsExactly(List.of(publicAddress), List.of(publicAddress));
    }

    private static OidcHttpTransport stubTransport(String jwksJson, String cacheControl) {
        return (URI uri, List<InetAddress> addresses, Duration timeout, int maxBytes) -> {
            if (DISCOVERY_URI.equals(uri.toString())) {
                return new OidcHttpTransport.Response(200,
                        "{\"issuer\":\"" + ISSUER + "\",\"jwks_uri\":\"" + JWKS_URI + "\"}", "");
            }
            if (JWKS_URI.equals(uri.toString())) {
                return new OidcHttpTransport.Response(200, jwksJson, cacheControl);
            }
            return new OidcHttpTransport.Response(404, "", "");
        };
    }

    private static String rsaAndEcJwks(String rsaKid, String ecKid) throws Exception {
        KeyPairGenerator rsaGen = KeyPairGenerator.getInstance("RSA");
        rsaGen.initialize(2048);
        KeyPair rsaPair = rsaGen.generateKeyPair();
        RSAPublicKey rsaPub = (RSAPublicKey) rsaPair.getPublic();

        KeyPairGenerator ecGen = KeyPairGenerator.getInstance("EC");
        ecGen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ecPair = ecGen.generateKeyPair();
        ECPublicKey ecPub = (ECPublicKey) ecPair.getPublic();

        Map<String, Object> doc = Map.of("keys", List.of(
                Map.of("kty", "RSA", "kid", rsaKid, "use", "sig", "alg", "RS256",
                        "n", unsignedB64Url(rsaPub.getModulus()),
                        "e", unsignedB64Url(rsaPub.getPublicExponent())),
                Map.of("kty", "EC", "kid", ecKid, "use", "sig", "alg", "ES256", "crv", "P-256",
                        "x", fixedCoordB64Url(ecPub.getW().getAffineX()),
                        "y", fixedCoordB64Url(ecPub.getW().getAffineY()))));
        return JSON.write(doc).text();
    }

    private static String unsignedB64Url(BigInteger value) {
        byte[] raw = value.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            byte[] stripped = new byte[raw.length - 1];
            System.arraycopy(raw, 1, stripped, 0, stripped.length);
            raw = stripped;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    private static String fixedCoordB64Url(BigInteger value) {
        byte[] raw = value.toByteArray();
        byte[] fixed = new byte[32];
        if (raw.length >= 32) {
            System.arraycopy(raw, raw.length - 32, fixed, 0, 32);
        } else {
            System.arraycopy(raw, 0, fixed, 32 - raw.length, raw.length);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(fixed);
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
                .isInstanceOf(TrustException.class)
                .extracting(e -> ((TrustException) e).code())
                .isEqualTo(TrustCode.CI_OIDC_REJECTED);
    }
}
