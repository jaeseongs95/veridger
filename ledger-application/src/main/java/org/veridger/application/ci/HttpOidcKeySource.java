// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import javax.net.ssl.SSLContext;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.DefaultClientTlsStrategy;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.ssl.SSLContexts;
import org.apache.hc.core5.util.Timeout;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.veridger.application.json.LedgerJson;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.domain.error.InfrastructureException;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;

/**
 * SSRF-hardened OIDC discovery and JWKS loader:
 * <ul>
 *   <li>Only queries issuers that have at least one active registered trust policy in the database;</li>
 *   <li>Accepts {@code https} URLs only, with no userinfo, query, fragment, or redirects;</li>
 *   <li>Requires {@code jwks_uri} to share the exact host of the registered {@code issuer};</li>
 *   <li>Blocks loopback, link-local, private/RFC1918, CGNAT, ULA, multicast, and unspecified addresses unless the
 *       matching policy explicitly allows private JWKS;</li>
 *   <li>Enforces strict connect/read timeouts and a 256 KiB response body cap using the JVM default trust store;</li>
 *   <li>Caches keys for at most 1 hour with a bounded cache and rate-limited {@code kid}-miss refreshes.</li>
 * </ul>
 */
@Component
public class HttpOidcKeySource implements OidcKeySource {

    private static final Logger LOG = LoggerFactory.getLogger(HttpOidcKeySource.class);

    public static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);
    public static final int MAX_RESPONSE_BYTES = 256 * 1024;
    public static final Duration MAX_CACHE_TTL = Duration.ofHours(1);
    public static final Duration KID_MISS_COOLDOWN = Duration.ofSeconds(30);
    private static final int MAX_CACHED_ISSUERS = 256;
    private static final int MIN_RSA_BITS = 2048;

    private record DiscoveryDocument(@Nullable String issuer, @Nullable String jwksUri) {
    }

    private record JwksDocument(@Nullable List<@Nullable JwkEntry> keys) {
    }

    private record JwkEntry(@Nullable String kty, @Nullable String kid, @Nullable String alg, @Nullable String use,
            @Nullable String n, @Nullable String e, @Nullable String crv, @Nullable String x, @Nullable String y) {
    }

    private record CacheKey(String issuer, boolean allowPrivateJwks) {
    }

    private record CachedKeys(List<VerificationKey> keys, Instant fetchedAt, Instant expiresAt) {
        boolean hasKid(@Nullable String kid) {
            if (kid == null || kid.isBlank()) {
                return !keys.isEmpty();
            }
            return keys.stream().anyMatch(k -> Objects.equals(kid, k.kid()));
        }
    }

    /** The lock of the fetches of one issuer, with the number of calls that hold or wait for it. */
    private static final class FetchLock {
        private int calls;
    }

    private final OidcTrustRepository trusts;
    private final LedgerJson json;
    private final Clock clock;
    private final OidcHttpTransport transport;
    private final OidcHttpTransport.HostResolver hostResolver;
    private final Map<CacheKey, CachedKeys> cache = new ConcurrentHashMap<>();
    /**
     * One lock for each issuer being fetched: the keys of one issuer are fetched by one call at a time, the others wait for its
     * answer. The last call to leave removes the lock, whether the fetch succeeded or not.
     */
    private final Map<CacheKey, FetchLock> fetchLocks = new ConcurrentHashMap<>();

    @Autowired
    public HttpOidcKeySource(OidcTrustRepository trusts, LedgerJson json, Clock clock) {
        this(trusts, json, clock, defaultTransport(), InetAddress::getAllByName);
    }

    HttpOidcKeySource(OidcTrustRepository trusts, LedgerJson json, Clock clock, OidcHttpTransport transport,
            OidcHttpTransport.HostResolver hostResolver) {
        this.trusts = trusts;
        this.json = json;
        this.clock = clock;
        this.transport = transport;
        this.hostResolver = hostResolver;
    }

    @Override
    public List<VerificationKey> resolveKeys(@Nullable String issuer, @Nullable String kid, boolean allowPrivateJwks) {
        if (issuer == null || issuer.isBlank() || !trusts.hasActivePolicyForIssuer(issuer)) {
            throw rejected();
        }
        CacheKey cacheKey = new CacheKey(issuer, allowPrivateJwks);
        List<VerificationKey> hit = usable(cache.get(cacheKey), kid, clock.instant());
        if (hit != null) {
            return hit;
        }
        FetchLock lock = joinFetch(cacheKey);
        try {
            synchronized (lock) {
                // another call may have fetched them while this one waited
                Instant now = clock.instant();
                hit = usable(cache.get(cacheKey), kid, now);
                if (hit != null) {
                    return hit;
                }
                CachedKeys loaded = fetchFresh(issuer, allowPrivateJwks, now);
                store(cacheKey, loaded);
                return loaded.keys();
            }
        } finally {
            leaveFetch(cacheKey);
        }
    }

    private FetchLock joinFetch(CacheKey cacheKey) {
        return fetchLocks.compute(cacheKey, (_, current) -> {
            FetchLock lock = current == null ? new FetchLock() : current;
            lock.calls++;
            return lock;
        });
    }

    private void leaveFetch(CacheKey cacheKey) {
        fetchLocks.computeIfPresent(cacheKey, (_, lock) -> {
            lock.calls--;
            return lock.calls == 0 ? null : lock;
        });
    }

    /** How many issuers are being fetched now. */
    int fetchesInProgress() {
        return fetchLocks.size();
    }

    /** How many issuers have cached keys now. */
    int cachedIssuers() {
        return cache.size();
    }

    /**
     * The cached keys when they answer: unexpired, and holding the kid or fetched within the cooldown of a missing kid;
     * otherwise {@code null}, and the keys are fetched again.
     */
    private static @Nullable List<VerificationKey> usable(@Nullable CachedKeys cached, @Nullable String kid,
            Instant now) {
        if (cached == null || !cached.expiresAt().isAfter(now)) {
            return null;
        }
        if (cached.hasKid(kid)) {
            return cached.keys();
        }
        if (cached.fetchedAt().plus(KID_MISS_COOLDOWN).isAfter(now)) {
            LOG.debug("OIDC JWKS kid-miss refresh suppressed by cooldown");
            return cached.keys();
        }
        return null;
    }

    /**
     * Caches the keys and keeps the cache within {@value #MAX_CACHED_ISSUERS} issuers: for a new issuer in a full cache it drops
     * the expired entries, then, when it is still full, the entry fetched longest ago. The other issuers keep their keys and the
     * cooldowns of their missing kids. One call stores at a time, so issuers fetched at once do not share the same free place.
     */
    private void store(CacheKey cacheKey, CachedKeys loaded) {
        synchronized (cache) {
            if (cache.size() >= MAX_CACHED_ISSUERS && !cache.containsKey(cacheKey)) {
                Instant now = clock.instant();
                cache.values().removeIf(cached -> !cached.expiresAt().isAfter(now));
                if (cache.size() >= MAX_CACHED_ISSUERS) {
                    Comparator<Map.Entry<CacheKey, CachedKeys>> byFetch = Comparator.comparing(e -> e.getValue().fetchedAt());
                    cache.entrySet().stream().min(byFetch).map(Map.Entry::getKey).ifPresent(cache::remove);
                }
            }
            cache.put(cacheKey, loaded);
        }
    }

    private CachedKeys fetchFresh(String issuer, boolean allowPrivateJwks, Instant now) {
        URI issuerUri = parseHttpsUri(issuer);
        // looked up once and checked: both requests go to these addresses, never to a second answer of the DNS
        List<InetAddress> addresses = checkedAddresses(issuerUri.getHost(), allowPrivateJwks);
        URI discoveryUri = buildDiscoveryUri(issuerUri);
        CheckedResponse discoveryResp = performGet(discoveryUri, addresses);
        DiscoveryDocument doc = decodeJson(discoveryResp.body(), DiscoveryDocument.class);
        if (doc.jwksUri() == null || doc.jwksUri().isBlank()) {
            throw rejected();
        }
        if (doc.issuer() != null && !doc.issuer().isBlank() && !Objects.equals(issuer, doc.issuer())) {
            throw rejected();
        }
        URI jwksUri = parseHttpsUri(doc.jwksUri().strip());
        if (!sameHost(issuerUri, jwksUri)) {
            LOG.warn("OIDC JWKS URI host mismatch for issuer {}", issuer);
            throw rejected();
        }
        CheckedResponse jwksResp = performGet(jwksUri, addresses);
        JwksDocument jwks = decodeJson(jwksResp.body(), JwksDocument.class);
        if (jwks.keys() == null || jwks.keys().isEmpty()) {
            throw rejected();
        }
        List<VerificationKey> parsed = parseKeys(jwks.keys());
        if (parsed.isEmpty()) {
            throw rejected();
        }
        Duration ttl = computeTtl(jwksResp.cacheControl());
        return new CachedKeys(List.copyOf(parsed), now, now.plus(ttl));
    }

    private record CheckedResponse(String body, @Nullable String cacheControl) {
    }

    private CheckedResponse performGet(URI uri, List<InetAddress> addresses) {
        try {
            OidcHttpTransport.Response resp = transport.get(uri, addresses, REQUEST_TIMEOUT, MAX_RESPONSE_BYTES);
            if (resp.statusCode() != 200 || resp.body() == null || resp.body().isBlank()) {
                throw rejected();
            }
            return new CheckedResponse(resp.body(), resp.cacheControl());
        } catch (IOException failure) {
            LOG.info("OIDC key fetch failed for {}: {}", uri.getHost(), failure.getMessage());
            throw rejected(failure);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw rejected(interrupted);
        }
    }

    private <T> T decodeJson(String body, Class<T> type) {
        // the JSON text null is valid JSON and holds no document
        if ("null".equals(body.strip())) {
            throw rejected();
        }
        try {
            return json.read(body, type);
        } catch (InfrastructureException invalid) {
            throw rejected(invalid);
        }
    }

    private static URI parseHttpsUri(String raw) {
        URI uri;
        try {
            uri = new URI(raw);
        } catch (URISyntaxException bad) {
            throw rejected(bad);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null || uri.getHost().isBlank()
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null) {
            throw rejected();
        }
        return uri;
    }

    private static URI buildDiscoveryUri(URI issuerUri) {
        String base = issuerUri.toString();
        String trimmed = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        try {
            return new URI(trimmed + "/.well-known/openid-configuration");
        } catch (URISyntaxException bad) {
            throw rejected(bad);
        }
    }

    private static boolean sameHost(URI issuerUri, URI jwksUri) {
        String h1 = issuerUri.getHost().toLowerCase(Locale.ROOT);
        String h2 = jwksUri.getHost().toLowerCase(Locale.ROOT);
        if (!Objects.equals(h1, h2)) {
            return false;
        }
        int p1 = issuerUri.getPort() == -1 ? 443 : issuerUri.getPort();
        int p2 = jwksUri.getPort() == -1 ? 443 : jwksUri.getPort();
        return p1 == p2;
    }

    /**
     * The addresses of the host, looked up once; each must be public unless the policy allows private JWKS. The requests are
     * made to exactly these addresses.
     */
    private List<InetAddress> checkedAddresses(String host, boolean allowPrivateJwks) {
        InetAddress[] addresses;
        try {
            addresses = hostResolver.resolve(host);
        } catch (UnknownHostException failure) {
            throw rejected(failure);
        }
        if (addresses.length == 0) {
            throw rejected();
        }
        for (InetAddress address : addresses) {
            if (!allowPrivateJwks && isNonPublicAddress(address)) {
                LOG.warn("OIDC JWKS target host {} resolved to non-public address", host);
                throw rejected();
            }
        }
        return List.of(addresses);
    }

    static boolean isNonPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        if (raw.length == 4) {
            return isNonPublicIpv4(raw[0], raw[1], raw[2]);
        }
        if (raw.length == 16) {
            // IPv4-mapped IPv6 ::ffff:0:0/96
            boolean mapped = true;
            for (int i = 0; i < 10; i++) {
                if (raw[i] != 0) {
                    mapped = false;
                    break;
                }
            }
            if (mapped && (raw[10] & 0xFF) == 0xFF && (raw[11] & 0xFF) == 0xFF) {
                return isNonPublicIpv4(raw[12], raw[13], raw[14]);
            }
            return isNonPublicIpv6(raw);
        }
        return true;
    }

    /**
     * Whether an IPv6 address (not IPv4-mapped) is outside the global unicast space: only 2000::/3 is public, so NAT64
     * (64:ff9b::/96), IPv4-compatible (::/96), unique local, link-local, multicast and every other reserved block are not.
     * Within 2000::/3, the IETF protocol assignments (2001::/23, which hold Teredo 2001::/32), the documentation blocks
     * (2001:db8::/32, 3fff::/20) are not public, and 6to4 (2002::/16) is as public as the IPv4 address it carries.
     */
    private static boolean isNonPublicIpv6(byte[] raw) {
        int b0 = raw[0] & 0xFF;
        int b1 = raw[1] & 0xFF;
        int b2 = raw[2] & 0xFF;
        int b3 = raw[3] & 0xFF;
        if ((b0 & 0xE0) != 0x20) {
            return true;
        }
        if (b0 == 0x20 && b1 == 0x01 && (b2 & 0xFE) == 0x00) {
            return true;
        }
        if (b0 == 0x20 && b1 == 0x01 && b2 == 0x0D && b3 == 0xB8) {
            return true;
        }
        if (b0 == 0x3F && b1 == 0xFF && (b2 & 0xF0) == 0x00) {
            return true;
        }
        if (b0 == 0x20 && b1 == 0x02) {
            return isNonPublicIpv4(raw[2], raw[3], raw[4]);
        }
        return false;
    }

    private static boolean isNonPublicIpv4(byte b0, byte b1, byte b2) {
        int o0 = b0 & 0xFF;
        int o1 = b1 & 0xFF;
        int o2 = b2 & 0xFF;
        // 0.0.0.0/8, 10.0.0.0/8, 127.0.0.0/8
        if (o0 == 0 || o0 == 10 || o0 == 127) {
            return true;
        }
        // 100.64.0.0/10 (CGNAT)
        if (o0 == 100 && (o1 & 0xC0) == 64) {
            return true;
        }
        // 169.254.0.0/16 (link-local), 172.16.0.0/12, 192.168.0.0/16
        if ((o0 == 169 && o1 == 254) || (o0 == 172 && o1 >= 16 && o1 <= 31) || (o0 == 192 && o1 == 168)) {
            return true;
        }
        // 192.0.0.0/24, 192.0.2.0/24, 192.88.99.0/24, 198.18.0.0/15, 198.51.100.0/24, 203.0.113.0/24, 224.0.0.0/4+
        return (o0 == 192 && o1 == 0 && (o2 == 0 || o2 == 2)) || (o0 == 192 && o1 == 88 && o2 == 99)
                || (o0 == 198 && (o1 == 18 || o1 == 19)) || (o0 == 198 && o1 == 51 && o2 == 100)
                || (o0 == 203 && o1 == 0 && o2 == 113) || o0 >= 224;
    }

    private static Duration computeTtl(@Nullable String cacheControl) {
        if (cacheControl == null || cacheControl.isBlank()) {
            return MAX_CACHE_TTL;
        }
        String lower = cacheControl.toLowerCase(Locale.ROOT);
        if (lower.contains("no-store") || lower.contains("no-cache")) {
            return Duration.ofSeconds(60);
        }
        for (String part : lower.split(",")) {
            String trimmed = part.strip();
            if (trimmed.startsWith("max-age=")) {
                try {
                    long sec = Long.parseLong(trimmed.substring("max-age=".length()).strip());
                    if (sec <= 0) {
                        return Duration.ofSeconds(60);
                    }
                    return Duration.ofSeconds(Math.min(sec, MAX_CACHE_TTL.toSeconds()));
                } catch (NumberFormatException ignored) {
                    return MAX_CACHE_TTL;
                }
            }
        }
        return MAX_CACHE_TTL;
    }

    private static List<VerificationKey> parseKeys(List<@Nullable JwkEntry> entries) {
        List<VerificationKey> out = new ArrayList<>();
        for (JwkEntry entry : entries) {
            if (entry == null || (entry.use() != null && !"sig".equals(entry.use()))) {
                continue;
            }
            PublicKey key = toPublicKey(entry);
            if (key != null) {
                out.add(new VerificationKey(entry.kid(), entry.alg(), key));
            }
        }
        return out;
    }

    private static @Nullable PublicKey toPublicKey(JwkEntry entry) {
        try {
            if ("RSA".equals(entry.kty()) && entry.n() != null && entry.e() != null) {
                BigInteger modulus = new BigInteger(1, Base64.getUrlDecoder().decode(entry.n()));
                BigInteger exponent = new BigInteger(1, Base64.getUrlDecoder().decode(entry.e()));
                if (modulus.bitLength() < MIN_RSA_BITS || exponent.compareTo(BigInteger.valueOf(3)) < 0) {
                    return null;
                }
                return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
            }
            if ("EC".equals(entry.kty()) && "P-256".equals(entry.crv()) && entry.x() != null && entry.y() != null) {
                BigInteger x = new BigInteger(1, Base64.getUrlDecoder().decode(entry.x()));
                BigInteger y = new BigInteger(1, Base64.getUrlDecoder().decode(entry.y()));
                AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
                params.init(new ECGenParameterSpec("secp256r1"));
                ECParameterSpec spec = params.getParameterSpec(ECParameterSpec.class);
                return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), spec));
            }
            return null;
        } catch (IllegalArgumentException | GeneralSecurityException invalid) {
            return null;
        }
    }

    /**
     * The transport of the server: Apache HttpClient with a resolver that answers the host of the request with the checked
     * addresses only (the HTTP client of the JDK always looks the host up itself). TLS is verified against the host name of the
     * URI with the trust store of the JVM; no redirect, retry, cookie or proxy of the system is used. Connecting and each read
     * wait at most the timeout, and a body still arriving once the timeout has passed is refused.
     */
    static OidcHttpTransport defaultTransport() {
        return defaultTransport(System::nanoTime);
    }

    /**
     * {@link #defaultTransport()} measuring the time limit of the exchange with the nanosecond clock {@code nanoClock}; a test
     * that is not about the time limit gives a clock that does not advance, so the load of the machine cannot fail it.
     */
    static OidcHttpTransport defaultTransport(LongSupplier nanoClock) {
        return defaultTransport(nanoClock, HttpOidcKeySource::client);
    }

    /** Builds the HTTP client of one exchange with the issuer at the checked addresses. */
    @FunctionalInterface
    interface ClientFactory {
        CloseableHttpClient client(URI uri, List<InetAddress> addresses, Timeout limit);
    }

    /**
     * {@link #defaultTransport(LongSupplier)} building its client with {@code clients}: the time limit of the exchange starts
     * once the client is built, so a slow build never counts against the issuer.
     */
    static OidcHttpTransport defaultTransport(LongSupplier nanoClock, ClientFactory clients) {
        return (uri, addresses, timeout, maxBytes) -> {
            try (CloseableHttpClient client = clients.client(uri, addresses, Timeout.of(timeout))) {
                HttpGet get = new HttpGet(uri);
                get.setHeader("Accept", "application/json");
                // the limit is the time of the exchange with the issuer: it starts when the request goes out, after the
                // client is built, so that building it never counts against the issuer
                long deadline = nanoClock.getAsLong() + timeout.toNanos();
                return client.execute(get, response -> {
                    int status = response.getCode();
                    Header cacheHeader = response.getFirstHeader("Cache-Control");
                    String cacheControl = cacheHeader == null ? "" : cacheHeader.getValue();
                    HttpEntity entity = response.getEntity();
                    if (status != 200 || entity == null) {
                        return new OidcHttpTransport.Response(status, "", cacheControl);
                    }
                    try (InputStream in = entity.getContent()) {
                        byte[] bytes = readBounded(in, maxBytes, deadline, nanoClock);
                        // a new decoder reports bytes that are not UTF-8 instead of replacing them
                        String body = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                        return new OidcHttpTransport.Response(status, body, cacheControl);
                    }
                });
            }
        };
    }

    /**
     * The client of one exchange: connections only to the checked addresses, within the limit, without redirects, retries
     * or cookies. The client owns its connection manager and closes it; a manager whose client cannot be built is closed here.
     */
    static CloseableHttpClient client(URI uri, List<InetAddress> addresses, Timeout limit) {
        return client(uri, addresses, limit, SSLContexts.createDefault());
    }

    /**
     * {@link #client(URI, List, Timeout)} with the certificates that {@code tls} trusts; the certificate must name the host of
     * the URI whatever it trusts.
     */
    static CloseableHttpClient client(URI uri, List<InetAddress> addresses, Timeout limit, SSLContext tls) {
        PoolingHttpClientConnectionManager connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(new PinnedAddresses(uri.getHost(), addresses))
                .setTlsSocketStrategy(new DefaultClientTlsStrategy(tls, HostnameVerificationPolicy.BUILTIN, null))
                .setDefaultConnectionConfig(ConnectionConfig.custom().setConnectTimeout(limit).setSocketTimeout(limit).build())
                .build();
        boolean built = false;
        try {
            RequestConfig request = RequestConfig.custom().setRedirectsEnabled(false).setResponseTimeout(limit).build();
            CloseableHttpClient client = HttpClients.custom().setConnectionManager(connections)
                    .setDefaultRequestConfig(request).disableRedirectHandling().disableAutomaticRetries()
                    .disableCookieManagement().build();
            built = true;
            return client;
        } finally {
            if (!built) {
                connections.close();
            }
        }
    }

    /** Answers the host of one request with the addresses that were checked, and any other name with no address. */
    static final class PinnedAddresses implements DnsResolver {
        private final String host;
        private final List<InetAddress> addresses;

        PinnedAddresses(String host, List<InetAddress> addresses) {
            if (addresses.isEmpty()) {
                throw new IllegalArgumentException("no address to connect to");
            }
            this.host = host;
            this.addresses = List.copyOf(addresses);
        }

        @Override
        public InetAddress[] resolve(String name) throws UnknownHostException {
            if (!host.equalsIgnoreCase(name)) {
                throw new UnknownHostException(name);
            }
            return addresses.toArray(InetAddress[]::new);
        }

        @Override
        public String resolveCanonicalHostname(String name) throws UnknownHostException {
            resolve(name);
            return name;
        }
    }

    /** The body up to {@code maxBytes}, read before {@code deadline} of the nanosecond clock {@code now}. */
    static byte[] readBounded(InputStream in, int maxBytes, long deadline, LongSupplier now) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > maxBytes) {
                throw new IOException("OIDC response exceeded " + maxBytes + " bytes");
            }
            if (now.getAsLong() - deadline > 0) {
                throw new IOException("OIDC response did not end within its time limit");
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static TrustException rejected() {
        return new TrustException(TrustCode.CI_OIDC_REJECTED, List.of());
    }

    private static TrustException rejected(Throwable cause) {
        return new TrustException(TrustCode.CI_OIDC_REJECTED, List.of(), Map.of(), cause);
    }
}
