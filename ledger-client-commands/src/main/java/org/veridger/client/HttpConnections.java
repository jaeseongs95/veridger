// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import javax.net.ssl.SSLContext;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslStoreBundle;
import org.springframework.util.PatternMatchUtils;
import org.springframework.util.StringUtils;
import org.veridger.commandline.FailureException;
import org.veridger.hookclient.CommandRequest;

/**
 * Which certificates the HTTP clients of the commands trust and present, and through which proxy they go. Java takes both from the
 * system properties of the process. A command runs in another process than the one that a person gave them to, so they come with
 * the call, and what is set up here has the meaning that Java gives them, for the clients of this call only.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class HttpConnections {

    /** Java reads this one once, when a program starts: it cannot be had for one call. */
    static final String SYSTEM_PROXIES = "java.net.useSystemProxies";

    private static final String TRUST_STORE = "javax.net.ssl.trustStore";
    private static final String KEY_STORE = "javax.net.ssl.keyStore";
    /** The name of a store that is no file, such as the one of Windows. */
    private static final String NO_FILE = "NONE";
    /** What Java trusts when nothing is given. */
    private static final Path CERTIFICATES_OF_JAVA = Path.of(System.getProperty("java.home"), "lib", "security", "cacerts");

    private final @Nullable SSLContext tls;
    private final @Nullable ProxySelector proxies;

    /** The connections of this process. */
    public static HttpConnections ofThisProcess() {
        return new HttpConnections(null, null);
    }

    /** Whether the caller has given anything for its connections, so that those of this process are not the right ones. */
    static boolean givenIn(CommandRequest request) {
        return hasStores(request.properties()) || Proxies.givenIn(request.properties());
    }

    /**
     * The connections as the process of the caller would make them.
     *
     * @throws FailureException if a store cannot be used
     */
    static HttpConnections of(CommandRequest request) {
        Map<String, String> properties = request.properties();
        return new HttpConnections(hasStores(properties) ? tls(properties, Path.of(request.folder())) : null,
                Proxies.givenIn(properties) ? new Proxies(properties) : null);
    }

    /** Sets a new client up for these connections. */
    public void applyTo(HttpClient.Builder client) {
        if (tls != null) {
            client.sslContext(tls);
        }
        if (proxies != null) {
            client.proxy(proxies);
        }
    }

    private static boolean hasStores(Map<String, String> properties) {
        return isGiven(TRUST_STORE, properties) || isGiven(KEY_STORE, properties);
    }

    private static SSLContext tls(Map<String, String> properties, Path folder) {
        KeyStore trusted = store(TRUST_STORE, properties, folder);
        KeyStore own = store(KEY_STORE, properties, folder);
        try {
            return SslBundle.of(SslStoreBundle.of(own, properties.get(KEY_STORE + "Password"), trusted)).createSslContext();
        } catch (IllegalStateException unusable) {
            throw unusable(KEY_STORE, properties, unusable);
        }
    }

    /** The store of these properties, or null when none of them is given. */
    private static @Nullable KeyStore store(String property, Map<String, String> properties, Path folder) {
        if (!isGiven(property, properties)) {
            return null;
        }
        String type = properties.getOrDefault(property + "Type", KeyStore.getDefaultType());
        String provider = properties.get(property + "Provider");
        String password = properties.get(property + "Password");
        try {
            KeyStore store = provider == null ? KeyStore.getInstance(type) : KeyStore.getInstance(type, provider);
            Path file = file(property, properties, folder);
            try (InputStream content = file == null ? null : Files.newInputStream(file)) {
                store.load(content, StringUtils.hasLength(password) ? password.toCharArray() : null);
            }
            return store;
        } catch (IOException | GeneralSecurityException | InvalidPathException unusable) {
            throw unusable(property, properties, unusable);
        }
    }

    /** The file of the store, if it has one. A trust store that is not there is the one of Java, as it is for Java itself. */
    private static @Nullable Path file(String property, Map<String, String> properties, Path folder) {
        String given = properties.getOrDefault(property, "");
        if (Objects.equals(given, NO_FILE)) {
            return null;
        }
        Path file = given.isEmpty() ? null : folder.resolve(given);
        if (Objects.equals(property, TRUST_STORE) && (file == null || !Files.isReadable(file))) {
            return CERTIFICATES_OF_JAVA;
        }
        return file;
    }

    private static boolean isGiven(String property, Map<String, String> properties) {
        return properties.keySet().stream().anyMatch(name -> name.startsWith(property));
    }

    /** The reason is the kind of the failure only: what a store throws is not for the terminal. */
    private static FailureException unusable(String property, Map<String, String> properties, Exception cause) {
        return new FailureException(ClientErrorCode.KEY_STORE_INVALID, cause, properties.getOrDefault(property, "-"), property,
                cause.getClass().getSimpleName());
    }

    /** The proxy of an address by the proxy properties of Java (java.base, Networking Properties). */
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    private static final class Proxies extends ProxySelector {

        /** The property names of the proxy of a scheme start with its name, and those of the one for every scheme with this. */
        private static final String ANY = "proxy";
        /** What Java never sends to a proxy, unless {@code http.nonProxyHosts} is given empty. */
        private static final String LOCAL = "localhost|127.*|[::1]|0.0.0.0|[::0]";

        private final Map<String, String> properties;

        static boolean givenIn(Map<String, String> properties) {
            return Stream.of("http." + ANY, "https." + ANY, ANY).anyMatch(kind -> StringUtils.hasLength(properties.get(kind + "Host")));
        }

        @Override
        public List<Proxy> select(URI address) {
            String scheme = address.getScheme().toLowerCase(Locale.ROOT);
            String ofScheme = scheme + "." + ANY;
            for (String kind : List.of(ofScheme, ANY)) {
                String host = properties.get(kind + "Host");
                if (StringUtils.hasLength(host)) {
                    return List.of(isDirect(address.getHost()) ? Proxy.NO_PROXY : new Proxy(Proxy.Type.HTTP,
                            InetSocketAddress.createUnresolved(host, port(scheme, kind, ofScheme, ANY))));
                }
            }
            return List.of(Proxy.NO_PROXY);
        }

        private boolean isDirect(String host) {
            String given = properties.get("http.nonProxyHosts");
            if (given != null && given.isEmpty()) {
                return false;
            }
            String patterns = given == null ? LOCAL : given + "|" + LOCAL;
            return PatternMatchUtils.simpleMatch(patterns.toLowerCase(Locale.ROOT).split("\\|"), host.toLowerCase(Locale.ROOT));
        }

        /** The port of the first of these kinds that has one, else the port of the scheme. */
        private int port(String scheme, String... kinds) {
            return Stream.of(kinds).map(kind -> properties.getOrDefault(kind + "Port", "")).filter(port -> port.matches("\\d{1,5}"))
                    .map(Integer::valueOf).findFirst().orElse(Objects.equals(scheme, "https") ? 443 : 80);
        }

        @Override
        public void connectFailed(URI address, SocketAddress proxy, IOException failure) {
            // the client reports the failure, and there is no other proxy to try
        }
    }
}
