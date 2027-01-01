// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigInteger;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.RSAKeyGenParameterSpec;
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
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.ci.OidcKeySource;
import org.veridger.application.json.LedgerJson;
import org.veridger.application.support.TestBeans;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic stub tests of the private-address permission, the DNS rebinding protection, the cache lifetime and the kid-miss
 * cooldown of {@link HttpOidcKeySource} without real network traffic; {@link HttpOidcKeySourceBoundaryTest} holds the refusals.
 */
@VeridgerKind("UNIT")
class HttpOidcKeySourceTest {

    private static final LedgerJson JSON = TestBeans.assemble(LedgerJson.class, List.of(JsonMapper.builder().build()));
    private static final String ISSUER = "https://idp.example.test";
    private static final String DISCOVERY_URI = ISSUER + "/.well-known/openid-configuration";
    private static final String JWKS_URI = ISSUER + "/.well-known/jwks.json";
    private static final KeyPair RSA = pair("RSA", new RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4));
    private static final KeyPair EC = pair("EC", new ECGenParameterSpec("secp256r1"));

    /** The loader of the keys with the clock and the network of the test. */
    private static HttpOidcKeySource source(OidcTrustRepository trusts, Clock clock, OidcHttpTransport transport,
            OidcHttpTransport.HostResolver resolver) {
        return TestBeans.assemble(HttpOidcKeySource.class, List.of(trusts, JsonMapper.builder().build(), clock, transport,
                resolver));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0921")
    @Test
    @DisplayName("a policy that allows private JWKS reads the keys from a private address, and a policy that does not is refused "
            + "instead of getting the keys cached for the first")
    void keysFromAPrivateAddressServeOnlyAPolicyThatAllowsIt() throws UnknownHostException {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer(ISSUER)).thenReturn(true);
        String jwksJson = rsaAndEcJwks("k-rsa", "k-ec");
        OidcHttpTransport okTransport = stubTransport(jwksJson, "max-age=600");

        // Explicitly allowed on policy -> succeeds even for loopback
        InetAddress loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        HttpOidcKeySource privateAllowed = source(trusts, Clock.fixed(Instant.parse("2026-12-13T00:00:00Z"), ZoneOffset.UTC), okTransport,
                _ -> new InetAddress[] {loopback});
        List<OidcKeySource.VerificationKey> keys = privateAllowed.resolveKeys(ISSUER, "k-rsa", true);
        assertThat(keys).hasSize(2);

        // A policy that disallows private JWKS must NOT reuse cached keys fetched with allowPrivateJwks=true
        assertRejected(() -> privateAllowed.resolveKeys(ISSUER, "k-rsa", false));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-0919")
    @Test
    @DisplayName("caches keys up to 1 hour and rate-limits kid-miss refreshes by cooldown")
    void cachesKeysAndRateLimitsKidMissRefresh() {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer(ISSUER)).thenReturn(true);
        TestClock clock = new TestClock(Instant.parse("2026-12-13T00:00:00Z"));
        AtomicInteger jwksFetches = new AtomicInteger();
        AtomicReference<String> currentJwks = new AtomicReference<>(rsaAndEcJwks("k-1", "k-ec-1"));

        OidcHttpTransport transport = (uri, _, _, _) -> {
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
        OidcHttpTransport.HostResolver publicDns = _ -> new InetAddress[] {
                InetAddress.getByAddress(new byte[] {(byte) 93, (byte) 184, (byte) 216, (byte) 34})};
        HttpOidcKeySource source = source(trusts, clock, transport, publicDns);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-UNIT-7640")
    @Test
    @DisplayName("the host is looked up once per refresh and both requests go to the checked addresses: a DNS that answers a "
            + "public address first and a private one after (rebinding) never steers a request to the private one")
    void bothRequestsGoToTheCheckedAddressesOnly() throws UnknownHostException {
        OidcTrustRepository trusts = mock(OidcTrustRepository.class);
        when(trusts.hasActivePolicyForIssuer(ISSUER)).thenReturn(true);
        InetAddress publicAddress = InetAddress.getByAddress(new byte[] {(byte) 93, (byte) 184, (byte) 216, (byte) 34});
        InetAddress privateAddress = InetAddress.getByAddress(new byte[] {10, 0, 0, 7});
        AtomicInteger lookups = new AtomicInteger();
        OidcHttpTransport.HostResolver rebinding = _ -> new InetAddress[] {
                lookups.getAndIncrement() == 0 ? publicAddress : privateAddress};
        List<List<InetAddress>> targets = new ArrayList<>();
        OidcHttpTransport stub = stubTransport(rsaAndEcJwks("k-1", "k-ec-1"), "");
        OidcHttpTransport recording = (uri, addresses, timeout, maxBytes) -> {
            targets.add(addresses);
            return stub.get(uri, addresses, timeout, maxBytes);
        };
        HttpOidcKeySource source = source(trusts, Clock.fixed(Instant.parse("2026-12-13T00:00:00Z"), ZoneOffset.UTC), recording, rebinding);

        assertThat(source.resolveKeys(ISSUER, "k-1", false)).hasSize(2);
        assertThat(lookups.get()).as("one lookup for the discovery and the JWKS request").isEqualTo(1);
        assertThat(targets).as("the discovery and the JWKS request").containsExactly(List.of(publicAddress), List.of(publicAddress));
    }

    private static OidcHttpTransport stubTransport(String jwksJson, String cacheControl) {
        return (uri, _, _, _) -> {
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

    private static KeyPair pair(String algorithm, AlgorithmParameterSpec parameters) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
            generator.initialize(parameters);
            return generator.generateKeyPair();
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String rsaAndEcJwks(String rsaKid, String ecKid) {
        RSAPublicKey rsaPub = (RSAPublicKey) RSA.getPublic();
        ECPublicKey ecPub = (ECPublicKey) EC.getPublic();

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
