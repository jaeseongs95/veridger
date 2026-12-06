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
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.error.ValidationReason;

/**
 * Canonical URI normalization and scope validation rules for OAuth 2.1 (RFC 8414, RFC 8707, RFC 9728, RFC 7591).
 */
public final class OAuthUriPolicy {

    public static final String SCOPE_MCP_TOOLS = "mcp:tools";
    public static final String SCOPE_OFFLINE_ACCESS = "offline_access";
    public static final List<String> SUPPORTED_SCOPES = List.of(SCOPE_MCP_TOOLS, SCOPE_OFFLINE_ACCESS);
    private static final Set<String> ALLOWED_SCOPE_SET = Set.copyOf(SUPPORTED_SCOPES);
    private static final Set<String> LOOPBACK_HOSTS = Set.of("127.0.0.1", "[::1]", "::1", "localhost");

    private OAuthUriPolicy() {
    }

    /**
     * Normalizes an absolute {@code http} or {@code https} resource or endpoint URI (lowercased scheme and host,
     * default port omitted, trailing slash stripped, no userinfo/query/fragment). Returns empty when malformed.
     */
    public static Optional<String> canonicalHttpUri(String raw) {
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
    public static Optional<String> originOf(String raw) {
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
     * Validates an OAuth 2.1 redirect URI: must be an absolute {@code https} URI or a loopback {@code http} URI
     * ({@code 127.0.0.1}, {@code [::1]}, {@code localhost}) without userinfo or {@code #fragment}.
     */
    public static Optional<String> validateRedirectUri(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 2000) {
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

    /** Validates and deduplicates a non-empty list of redirect URIs for owner/CLI administration. */
    public static List<String> requireValidRedirectUris(List<String> uris) {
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
     * Validates and canonicalizes a space-delimited OAuth {@code scope} parameter. Blank or omitted scope defaults to
     * {@code "mcp:tools offline_access"}. Any unsupported scope token returns empty.
     */
    public static Optional<String> normalizeScopes(String rawScope) {
        if (rawScope == null || rawScope.isBlank()) {
            return Optional.of(SCOPE_MCP_TOOLS + " " + SCOPE_OFFLINE_ACCESS);
        }
        Set<String> tokens = new LinkedHashSet<>();
        tokens.add(SCOPE_MCP_TOOLS);
        for (String part : rawScope.strip().split("\\s+")) {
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
    public static Optional<String> narrowScopes(String narrowedScope, String grantedScopes) {
        if (narrowedScope == null || narrowedScope.isBlank()) {
            return Optional.of(grantedScopes);
        }
        Set<String> grantedSet = Set.of(grantedScopes.strip().split("\\s+"));
        Set<String> requested = new LinkedHashSet<>();
        for (String part : narrowedScope.strip().split("\\s+")) {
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

    private static String normalizePath(String rawPath) {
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
