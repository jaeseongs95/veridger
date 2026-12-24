// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Canonical URI normalization and scope validation rules for OAuth 2.1 (RFC 8414, RFC 8707, RFC 9728, RFC 7591).
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class OAuthUriPolicy {

    public static final String SCOPE_MCP_TOOLS = "mcp:tools";
    public static final String SCOPE_OFFLINE_ACCESS = "offline_access";
    public static final List<String> SUPPORTED_SCOPES = List.of(SCOPE_MCP_TOOLS, SCOPE_OFFLINE_ACCESS);
    public static final int DCR_CLIENT_NAME_MAX = 64;
    public static final int MAX_DCR_REDIRECT_HOSTS = 32;
    private static final Set<String> ALLOWED_SCOPE_SET = Set.copyOf(SUPPORTED_SCOPES);
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "[::1]", "::1", "localhost");
    private static final Set<String> LOOPBACK_IP_LITERALS = Set.of("127.0.0.1", "[::1]");
    private static final Pattern IPV4_OCTET = Pattern.compile("[0-9]{1,3}");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern DOT = Pattern.compile("\\.");
    private static final Pattern WILDCARD_SEGMENT = Pattern.compile("[A-Za-z0-9._-]+");
    private static final int MAX_WILDCARD_SEGMENT_LENGTH = 512;

    /**
     * Normalizes an absolute resource or endpoint URI (lowercased scheme and host, default port omitted, trailing slash
     * stripped, no userinfo/query/fragment). The scheme is {@code https}; plain {@code http} is accepted only for a
     * loopback host ({@code localhost}, {@code 127.0.0.0/8}, {@code [::1]}), as RFC 8414 section 2 requires TLS for an
     * issuer. Returns empty when malformed or when a non-loopback host is not {@code https}.
     */
    public static Optional<String> canonicalHttpUri(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        URI parsed;
        try {
            parsed = new URI(raw.strip());
        } catch (URISyntaxException invalid) {
            return Optional.empty();
        }
        if (parsed.getScheme() == null || parsed.getHost() == null || parsed.getRawUserInfo() != null
                || parsed.getRawQuery() != null || parsed.getRawFragment() != null) {
            return Optional.empty();
        }
        String scheme = parsed.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return Optional.empty();
        }
        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        if ("http".equals(scheme) && !isLoopbackServerHost(host)) {
            return Optional.empty();
        }
        int port = parsed.getPort();
        boolean defaultPort = port < 0 || ("http".equals(scheme) && port == 80)
                || ("https".equals(scheme) && port == 443);
        String rawPath = parsed.getRawPath();
        String path = normalizePath(rawPath);
        StringBuilder out = new StringBuilder();
        out.append(scheme).append("://").append(host);
        if (!defaultPort) {
            out.append(':').append(port);
        }
        out.append(path);
        return Optional.of(out.toString());
    }

    /** Extracts the normalized origin ({@code scheme://host[:nonDefaultPort]}) of a canonical HTTP(S) URI. */
    public static Optional<String> originOf(@Nullable String raw) {
        Optional<String> canonical = canonicalHttpUri(raw);
        if (canonical.isEmpty()) {
            return Optional.empty();
        }
        URI uri = URI.create(canonical.orElseThrow());
        StringBuilder out = new StringBuilder();
        out.append(uri.getScheme()).append("://").append(uri.getHost());
        if (uri.getPort() > 0) {
            out.append(':').append(uri.getPort());
        }
        return Optional.of(out.toString());
    }

    /**
     * Validates a concrete OAuth 2.1 redirect URI: must be an absolute {@code https} URI or a loopback {@code http} URI
     * ({@code 127.0.0.1}, {@code [::1]}, {@code localhost}) without userinfo, {@code #fragment}, or wildcard
     * {@code '*'}.
     */
    public static Optional<String> validateRedirectUri(@Nullable String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 2000 || raw.indexOf('*') >= 0) {
            return Optional.empty();
        }
        String trimmed = raw.strip();
        if (!Objects.equals(raw, trimmed)) {
            return Optional.empty();
        }
        URI parsed;
        try {
            parsed = new URI(trimmed);
        } catch (URISyntaxException invalid) {
            return Optional.empty();
        }
        if (parsed.getScheme() == null || parsed.getHost() == null || parsed.getRawUserInfo() != null
                || parsed.getRawFragment() != null) {
            return Optional.empty();
        }
        String scheme = parsed.getScheme().toLowerCase(Locale.ROOT);
        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        if ("https".equals(scheme)) {
            return Optional.of(trimmed);
        }
        if ("http".equals(scheme) && LOOPBACK_HOSTS.contains(host)) {
            return Optional.of(trimmed);
        }
        return Optional.empty();
    }

    /**
     * Validates a redirect URI for a manually registered OAuth client: accepts everything {@link #validateRedirectUri}
     * accepts, plus a tightly bounded trailing single-segment path wildcard ({@code https://<host>/<prefix>/*}) with at
     * least one fixed non-empty path segment and no userinfo, query, or fragment.
     */
    public static Optional<String> validateManualRedirectUri(@Nullable String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 2000) {
            return Optional.empty();
        }
        String trimmed = raw.strip();
        if (!Objects.equals(raw, trimmed)) {
            return Optional.empty();
        }
        int star = trimmed.indexOf('*');
        if (star < 0) {
            return validateRedirectUri(trimmed);
        }
        if (!trimmed.endsWith("/*") || star != trimmed.length() - 1) {
            return Optional.empty();
        }
        String base = trimmed.substring(0, trimmed.length() - 1);
        URI parsed;
        try {
            parsed = new URI(base);
        } catch (URISyntaxException invalid) {
            return Optional.empty();
        }
        if (parsed.getScheme() == null || !"https".equalsIgnoreCase(parsed.getScheme())
                || parsed.getHost() == null || parsed.getRawUserInfo() != null
                || parsed.getRawQuery() != null || parsed.getRawFragment() != null) {
            return Optional.empty();
        }
        if (isInvalidWildcardPrefixPath(parsed.getRawPath()) || isInvalidWildcardPrefixPath(parsed.getPath())) {
            return Optional.empty();
        }
        return Optional.of(trimmed);
    }

    /**
     * Whether a redirect URI of an authorization request matches a registered one: the requested URI must be a valid
     * concrete redirect URI, and must match either by exact string equality, by a manual trailing single-segment HTTPS
     * path wildcard ({@code https://<host>/<prefix>/*}), or, for a loopback IP literal ({@code http://127.0.0.1} or
     * {@code http://[::1]}), by any port (RFC 8252 section 7.3).
     */
    public static boolean redirectUriMatches(@Nullable String registered, @Nullable String requested) {
        if (registered == null || requested == null || validateRedirectUri(requested).isEmpty()) {
            return false;
        }
        if (Objects.equals(registered, requested)) {
            return true;
        }
        if (isManualPathWildcard(registered)) {
            return matchesManualPathWildcard(registered, requested);
        }
        Optional<URI> registeredLoopback = loopbackIpRedirect(registered);
        Optional<URI> requestedLoopback = loopbackIpRedirect(requested);
        if (registeredLoopback.isEmpty() || requestedLoopback.isEmpty()) {
            return false;
        }
        URI left = registeredLoopback.orElseThrow();
        URI right = requestedLoopback.orElseThrow();
        return left.getHost().equalsIgnoreCase(right.getHost())
                && Objects.equals(left.getRawPath(), right.getRawPath())
                && Objects.equals(left.getRawQuery(), right.getRawQuery());
    }

    private static boolean isManualPathWildcard(String registered) {
        return registered.indexOf('*') >= 0 && validateManualRedirectUri(registered).isPresent();
    }

    private static boolean matchesManualPathWildcard(String registered, String requested) {
        URI patternBase = URI.create(registered.substring(0, registered.length() - 1));
        URI req = URI.create(requested);
        if (!"https".equalsIgnoreCase(req.getScheme())
                || !patternBase.getHost().equalsIgnoreCase(req.getHost())
                || effectiveHttpsPort(patternBase) != effectiveHttpsPort(req)
                || req.getRawQuery() != null) {
            return false;
        }
        String prefix = patternBase.getRawPath();
        String reqPath = req.getRawPath();
        if (!reqPath.startsWith(prefix)) {
            return false;
        }
        String segment = reqPath.substring(prefix.length());
        return !segment.isEmpty()
                && segment.length() <= MAX_WILDCARD_SEGMENT_LENGTH
                && !".".equals(segment)
                && !"..".equals(segment)
                && WILDCARD_SEGMENT.matcher(segment).matches();
    }

    private static int effectiveHttpsPort(URI uri) {
        int port = uri.getPort();
        return port < 0 ? 443 : port;
    }

    private static boolean isInvalidWildcardPrefixPath(String path) {
        if (path.length() <= 1 || path.contains("//")) {
            return true;
        }
        String inner = path.substring(1, path.length() - 1);
        for (String segment : inner.split("/", -1)) {
            if (".".equals(segment) || "..".equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static Optional<URI> loopbackIpRedirect(String raw) {
        if (validateRedirectUri(raw).isEmpty()) {
            return Optional.empty();
        }
        URI parsed = URI.create(raw);
        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        if (!"http".equalsIgnoreCase(parsed.getScheme()) || !LOOPBACK_IP_LITERALS.contains(host)) {
            return Optional.empty();
        }
        return Optional.of(parsed);
    }

    /** Validates and deduplicates a non-empty list of concrete redirect URIs. */
    public static List<String> requireValidRedirectUris(@Nullable List<@Nullable String> uris) {
        if (uris == null || uris.isEmpty() || uris.size() > 10) {
            throw ValidationException.invalid("redirect_uris", ValidationReason.MUST_HOLD_ITEMS, "1", "10");
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String uri : uris) {
            String checked = validateRedirectUri(uri)
                    .orElseThrow(() -> ValidationException.invalid("redirect_uris",
                            ValidationReason.OAUTH_REDIRECT_URI_INVALID));
            distinct.add(checked);
        }
        return List.copyOf(distinct);
    }

    /**
     * Validates and deduplicates a non-empty list of redirect URIs for manually registered clients (accepting bounded
     * trailing single-segment HTTPS path wildcards).
     */
    public static List<String> requireValidManualRedirectUris(@Nullable List<@Nullable String> uris) {
        if (uris == null || uris.isEmpty() || uris.size() > 10) {
            throw ValidationException.invalid("redirect_uris", ValidationReason.MUST_HOLD_ITEMS, "1", "10");
        }
        Set<String> distinct = new LinkedHashSet<>();
        for (String uri : uris) {
            String checked = validateManualRedirectUri(uri)
                    .orElseThrow(() -> ValidationException.invalid("redirect_uris",
                            ValidationReason.OAUTH_REDIRECT_URI_INVALID));
            distinct.add(checked);
        }
        return List.copyOf(distinct);
    }

    /** Whether {@code raw} is a valid concrete redirect URI whose host is loopback ({@code 127.0.0.1}, {@code [::1]}, or {@code localhost}). */
    public static boolean isLoopbackRedirectUri(@Nullable String raw) {
        Optional<String> checked = validateRedirectUri(raw);
        if (checked.isEmpty()) {
            return false;
        }
        URI parsed = URI.create(checked.orElseThrow());
        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        return LOOPBACK_HOSTS.contains(host);
    }

    /**
     * Whether {@code raw} is allowed as a redirect URI for a dynamically registered (DCR) client under the owner's
     * exact https host allowlist. Loopback redirects ({@code 127.0.0.1}, {@code [::1]}, {@code localhost}) are always
     * allowed; non-loopback {@code https} redirects are allowed only when their lowercased host is an exact entry in
     * {@code allowedHttpsHosts}. When {@code allowedHttpsHosts} is empty, only loopback redirects are allowed.
     */
    public static boolean isAllowedDcrRedirectUri(@Nullable String raw, @Nullable List<String> allowedHttpsHosts) {
        Optional<String> checked = validateRedirectUri(raw);
        if (checked.isEmpty()) {
            return false;
        }
        URI parsed = URI.create(checked.orElseThrow());
        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        if (LOOPBACK_HOSTS.contains(host)) {
            return true;
        }
        return allowedHttpsHosts != null && allowedHttpsHosts.contains(host);
    }

    /**
     * Validates an exact https hostname for the DCR redirect host allowlist (no scheme, port, path, wildcard, or
     * whitespace) and returns its canonical lowercase form.
     */
    public static Optional<String> validateRedirectHost(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String trimmed = raw.strip().toLowerCase(Locale.ROOT);
        if (!isValidRedirectHost(trimmed)) {
            return Optional.empty();
        }
        return Optional.of(trimmed);
    }

    private static boolean isValidRedirectHost(String host) {
        if (host.length() > 253) {
            return false;
        }
        for (String label : DOT.split(host, -1)) {
            if (!isValidHostLabel(label)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isValidHostLabel(String label) {
        int len = label.length();
        if (len < 1 || len > 63) {
            return false;
        }
        if (isNoAsciiLowerAlnum(label.charAt(0)) || isNoAsciiLowerAlnum(label.charAt(len - 1))) {
            return false;
        }
        for (int i = 1; i < len - 1; i++) {
            char c = label.charAt(i);
            if (isNoAsciiLowerAlnum(c) && c != '-') {
                return false;
            }
        }
        return true;
    }

    private static boolean isNoAsciiLowerAlnum(char c) {
        return (c < 'a' || c > 'z') && (c < '0' || c > '9');
    }

    /** Validates and deduplicates 0 to {@value #MAX_DCR_REDIRECT_HOSTS} exact DCR redirect hostnames. */
    public static List<String> requireValidDcrRedirectHosts(@Nullable List<@Nullable String> hosts) {
        if (hosts == null || hosts.isEmpty()) {
            return List.of();
        }
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : hosts) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String valid = validateRedirectHost(raw)
                    .orElseThrow(() -> ValidationException.invalid("dcr_redirect_hosts",
                            ValidationReason.OAUTH_REDIRECT_HOST_INVALID));
            normalized.add(valid);
        }
        if (normalized.size() > MAX_DCR_REDIRECT_HOSTS) {
            throw ValidationException.invalid("dcr_redirect_hosts", ValidationReason.MUST_HOLD_ITEMS,
                    "0", Integer.toString(MAX_DCR_REDIRECT_HOSTS));
        }
        return List.copyOf(normalized);
    }

    /** Extracts the lowercased host of a valid redirect URI for prominent consent-screen display, or empty if invalid. */
    public static String extractRedirectHost(@Nullable String redirectUri) {
        if (redirectUri == null || redirectUri.isBlank()) {
            return "";
        }
        try {
            URI parsed = new URI(redirectUri.strip());
            return parsed.getHost() == null ? "" : parsed.getHost().toLowerCase(Locale.ROOT);
        } catch (URISyntaxException invalid) {
            return "";
        }
    }

    /**
     * Validates a DCR {@code client_name}: blank/null is permitted (replaced by default name), otherwise the trimmed
     * name must be 1..{@value #DCR_CLIENT_NAME_MAX} characters and contain no Unicode control ({@code Cc}), format /
     * bidirectional ({@code Cf}), surrogate ({@code Cs}), or line/paragraph separator ({@code Zl}/{@code Zp}) code points.
     */
    public static boolean isValidDcrClientName(@Nullable String raw) {
        if (raw == null) {
            return true;
        }
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                    || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR) {
                return false;
            }
            i += Character.charCount(cp);
        }
        String trimmed = raw.strip();
        return trimmed.length() <= DCR_CLIENT_NAME_MAX;
    }

    /**
     * Validates and canonicalizes a space-delimited OAuth {@code scope} parameter. Blank or omitted scope defaults to
     * {@code "mcp:tools offline_access"}. Any unsupported scope token returns empty.
     */
    public static Optional<String> normalizeScopes(@Nullable String rawScope) {
        if (rawScope == null || rawScope.isBlank()) {
            return Optional.of(SCOPE_MCP_TOOLS + " " + SCOPE_OFFLINE_ACCESS);
        }
        Set<String> tokens = new LinkedHashSet<>();
        tokens.add(SCOPE_MCP_TOOLS);
        for (String part : WHITESPACE.split(rawScope.strip())) {
            if (!part.isEmpty()) {
                if (!ALLOWED_SCOPE_SET.contains(part)) {
                    return Optional.empty();
                }
                tokens.add(part);
            }
        }
        List<String> ordered = new ArrayList<>();
        for (String supported : SUPPORTED_SCOPES) {
            if (tokens.contains(supported)) {
                ordered.add(supported);
            }
        }
        return Optional.of(String.join(" ", ordered));
    }

    /**
     * Checks that {@code narrowedScope} is a valid subset of {@code grantedScopes} during refresh-token exchange.
     */
    public static Optional<String> narrowScopes(@Nullable String narrowedScope, String grantedScopes) {
        if (narrowedScope == null || narrowedScope.isBlank()) {
            return Optional.of(grantedScopes);
        }
        Set<String> grantedSet = Set.of(WHITESPACE.split(grantedScopes.strip()));
        Set<String> requested = new LinkedHashSet<>();
        for (String part : WHITESPACE.split(narrowedScope.strip())) {
            if (!part.isEmpty()) {
                if (!grantedSet.contains(part)) {
                    return Optional.empty();
                }
                requested.add(part);
            }
        }
        if (requested.isEmpty()) {
            return Optional.empty();
        }
        List<String> ordered = new ArrayList<>();
        for (String supported : SUPPORTED_SCOPES) {
            if (requested.contains(supported)) {
                ordered.add(supported);
            }
        }
        return Optional.of(String.join(" ", ordered));
    }

    /**
     * Whether a lowercased URI host names this machine: {@code localhost}, an IPv4 literal of {@code 127.0.0.0/8} or
     * the IPv6 literal {@code [::1]}.
     */
    static boolean isLoopbackServerHost(String host) {
        if ("localhost".equals(host) || "[::1]".equals(host)) {
            return true;
        }
        String[] octets = DOT.split(host, -1);
        if (octets.length != 4 || !"127".equals(octets[0])) {
            return false;
        }
        for (String octet : octets) {
            if (!IPV4_OCTET.matcher(octet).matches() || Integer.parseInt(octet) > 255) {
                return false;
            }
        }
        return true;
    }

    /** Whether a space-delimited scope string holds {@code scope} as one of its tokens. */
    public static boolean containsScope(@Nullable String scopes, String scope) {
        if (scopes == null || scopes.isBlank()) {
            return false;
        }
        return List.of(WHITESPACE.split(scopes.strip())).contains(scope);
    }

    private static String normalizePath(@Nullable String rawPath) {
        if (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath)) {
            return "";
        }
        String trimmed = rawPath;
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return "/".equals(trimmed) ? "" : trimmed;
    }
}
