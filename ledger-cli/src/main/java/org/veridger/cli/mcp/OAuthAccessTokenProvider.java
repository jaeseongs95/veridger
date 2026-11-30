// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Desktop;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.OAuth2RefreshTokenGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.RestClientRefreshTokenTokenResponseClient;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import tools.jackson.databind.json.JsonMapper;

/** OAuth 2.1 Authorization Code + PKCE login and refresh for the standalone CLI. */
@Component
public class OAuthAccessTokenProvider {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration LOGIN_TIMEOUT = Duration.ofMinutes(5);
    private static final Duration EXPIRY_SKEW = Duration.ofSeconds(30);
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final HttpClient noRedirectHttp = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final JsonMapper json;
    private final CliOutput output;
    private final CliMessages messages;
    private final OAuthTokenCache tokenCache;
    private final AuthorizationBrowser browser;
    private final Clock clock;
    private final RestClient tokenRestClient;
    private final java.security.SecureRandom random = new java.security.SecureRandom();

    @Autowired
    public OAuthAccessTokenProvider(JsonMapper json, CliOutput output, CliMessages messages,
            OAuthTokenCache tokenCache) {
        this(json, output, messages, tokenCache, OAuthAccessTokenProvider::openBrowser, Clock.systemUTC());
    }

    OAuthAccessTokenProvider(JsonMapper json, CliOutput output, CliMessages messages, OAuthTokenCache tokenCache,
            AuthorizationBrowser browser, Clock clock) {
        this.json = json;
        this.output = output;
        this.messages = messages;
        this.tokenCache = tokenCache;
        this.browser = browser;
        this.clock = clock;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(noRedirectHttp);
        requestFactory.setReadTimeout(HTTP_TIMEOUT);
        this.tokenRestClient = RestClient.builder().requestFactory(requestFactory)
                .configureMessageConverters(converters -> converters.disableDefaults()
                        .addCustomConverter(new FormHttpMessageConverter())
                        .addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter()))
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build();
    }

    /**
     * Reuses a protected cached credential, refreshes it when expired, and otherwise performs the PKCE browser flow. When the
     * private credential storage cannot be used (the folder cannot be made private to this account, an existing one is exposed,
     * a file cannot be read or written), nothing is stored anywhere else: the sign-in goes on without a cache, as the CLI did
     * before it had one, and a warning on the standard error says why. Failures are told apart: unusable server metadata
     * ({@link ErrorCode#MCP_OAUTH_METADATA_FAILED}) and a browser sign-in or token request that did not complete
     * ({@link ErrorCode#MCP_OAUTH_FAILED}).
     */
    public String login(URI resource) {
        try {
            String requestedResource = normalizeUri(resource.toASCIIString());
            ResourceMetadata protectedResource;
            AuthorizationMetadata authorization;
            String normalizedResource;
            String issuer;
            String tokenEndpoint;
            try {
                protectedResource = readResourceMetadata(resource);
                authorization = readAuthorizationMetadata(resource, protectedResource);
                normalizedResource = normalizeUri(protectedResource.resource());
                if (!sameOrigin(requestedResource, normalizedResource)) {
                    throw metadataFailed();
                }
                String declaredIssuer = normalizeUri(protectedResource.authorizationServers().getFirst());
                issuer = normalizeUri(authorization.issuer() == null ? declaredIssuer : authorization.issuer());
                if (authorization.issuer() != null && protectedResource.authorizationServers().stream()
                        .map(OAuthAccessTokenProvider::normalizeUri).noneMatch(issuer::equals)) {
                    throw metadataFailed();
                }
                tokenEndpoint = normalizeUri(authorization.tokenEndpoint());
            } catch (FailureException failure) {
                throw failure;
            } catch (IOException | RuntimeException unusable) {
                throw metadataFailed();
            }

            try (CacheSession cache = new CacheSession(requestedResource, normalizedResource, issuer)) {
                Optional<OAuthTokenCache.Entry> cached = cache.read();
                if (cached.isPresent()) {
                    OAuthTokenCache.Entry entry = cached.orElseThrow();
                    if (sameEndpoint(entry.tokenEndpoint(), tokenEndpoint) && isValid(entry)) {
                        return entry.accessToken();
                    }
                    if (sameEndpoint(entry.tokenEndpoint(), tokenEndpoint) && !blank(entry.refreshToken())) {
                        try {
                            OAuthTokenCache.Entry refreshed = refresh(entry, protectedResource.resource(), issuer,
                                    authorization, tokenEndpoint);
                            cache.write(refreshed);
                            return refreshed.accessToken();
                        } catch (OAuth2AuthorizationException rejected) {
                            if (!"invalid_grant".equals(rejected.getError().getErrorCode())) {
                                throw failed();
                            }
                            cache.invalidate();
                        }
                    }
                }
                OAuthTokenCache.Entry entry = browserLogin(protectedResource, authorization, requestedResource,
                        normalizedResource, issuer, tokenEndpoint);
                cache.write(entry);
                return entry.accessToken();
            }
        } catch (FailureException failure) {
            throw failure;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failed();
        } catch (IOException | ExecutionException | TimeoutException | RuntimeException failure) {
            throw failed();
        }
    }

    /**
     * The cache for one sign-in. When the private storage cannot be used it says so once on the warning channel and then acts
     * as an empty cache that keeps nothing, so the sign-in goes on and no credential is written outside the private folder.
     */
    private final class CacheSession implements AutoCloseable {

        private OAuthTokenCache.Locked locked;

        CacheSession(String requestedResource, String resource, String issuer) {
            try {
                locked = tokenCache.lock(requestedResource, resource, issuer);
            } catch (IOException | SecurityException | UnsupportedOperationException unusable) {
                unavailable(unusable);
            }
        }

        Optional<OAuthTokenCache.Entry> read() {
            if (locked == null) {
                return Optional.empty();
            }
            try {
                return locked.read();
            } catch (IOException | SecurityException | UnsupportedOperationException unusable) {
                unavailable(unusable);
                return Optional.empty();
            }
        }

        void write(OAuthTokenCache.Entry entry) {
            if (locked == null) {
                return;
            }
            try {
                locked.write(entry);
            } catch (IOException | SecurityException | UnsupportedOperationException unusable) {
                unavailable(unusable);
            }
        }

        void invalidate() {
            if (locked == null) {
                return;
            }
            try {
                locked.invalidate();
            } catch (IOException | SecurityException | UnsupportedOperationException unusable) {
                unavailable(unusable);
            }
        }

        private void unavailable(Exception failure) {
            IOException unlockFailure = release();
            if (unlockFailure != null) {
                failure.addSuppressed(unlockFailure);
            }
            warn(failure);
        }

        @Override
        public void close() {
            IOException unlockFailure = release();
            if (unlockFailure != null) {
                warn(unlockFailure);
            }
        }

        private void warn(Exception failure) {
            String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
            output.warn(messages.get("mcp.oauth.cache.unavailable", tokenCache.directory().toString(), reason));
        }

        /** Gives the lock up; the failure to do so, if any, is for the caller to tell. */
        private IOException release() {
            OAuthTokenCache.Locked held = locked;
            locked = null;
            if (held == null) {
                return null;
            }
            try {
                held.close();
                return null;
            } catch (IOException unlockFailure) {
                return unlockFailure;
            }
        }
    }

    private OAuthTokenCache.Entry browserLogin(ResourceMetadata protectedResource,
            AuthorizationMetadata authorization, String requestedResource, String normalizedResource, String issuer,
            String tokenEndpoint)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {
        HttpServer callback = null;
        try {
            callback = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            String redirectUri = "http://127.0.0.1:" + callback.getAddress().getPort() + "/oauth/callback";
            Registration registration = register(authorization.registrationEndpoint(), redirectUri);
            String state = randomUrl(32);
            CompletableFuture<Callback> completed = new CompletableFuture<>();
            callback.createContext("/oauth/callback", exchange -> receive(exchange, state, completed));
            callback.start();

            OAuth2AuthorizationRequest.Builder requestBuilder = OAuth2AuthorizationRequest.authorizationCode()
                    .authorizationUri(authorization.authorizationEndpoint())
                    .clientId(registration.clientId())
                    .redirectUri(redirectUri)
                    .state(state)
                    .additionalParameters(parameters -> parameters.put("resource", protectedResource.resource()));
            if (authorization.scopesSupported() != null
                    && authorization.scopesSupported().contains("offline_access")) {
                requestBuilder.scopes(Set.of("offline_access"));
            }
            OAuth2AuthorizationRequestCustomizers.withPkce().accept(requestBuilder);
            OAuth2AuthorizationRequest authorizationRequest = requestBuilder.build();
            output.info(messages.get("mcp.oauth.open", authorizationRequest.getAuthorizationRequestUri()));
            browser.open(URI.create(authorizationRequest.getAuthorizationRequestUri()));

            Callback result = completed.get(LOGIN_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (result.error() != null || result.code() == null) {
                throw failed();
            }
            OAuth2AuthorizationResponse authorizationResponse = OAuth2AuthorizationResponse.success(result.code())
                    .redirectUri(redirectUri).state(result.state()).build();
            OAuth2AuthorizationExchange exchange = new OAuth2AuthorizationExchange(authorizationRequest,
                    authorizationResponse);
            OAuth2AuthorizationCodeGrantRequest grant = new OAuth2AuthorizationCodeGrantRequest(
                    clientRegistration(registration.clientId(), redirectUri, authorization, tokenEndpoint), exchange);
            RestClientAuthorizationCodeTokenResponseClient client = new RestClientAuthorizationCodeTokenResponseClient();
            client.setRestClient(tokenRestClient);
            client.addParametersConverter(ignored -> resourceParameter(protectedResource.resource()));
            TokenValues values = tokenValues(client.getTokenResponse(grant), null);
            return new OAuthTokenCache.Entry(requestedResource, normalizedResource, issuer, registration.clientId(),
                    redirectUri, tokenEndpoint, values.accessToken(), values.refreshToken(),
                    values.expiresAtEpochMillis());
        } finally {
            if (callback != null) {
                callback.stop(0);
            }
        }
    }

    private OAuthTokenCache.Entry refresh(OAuthTokenCache.Entry cached, String resource, String issuer,
            AuthorizationMetadata authorization, String tokenEndpoint) {
        ClientRegistration registration = clientRegistration(cached.clientId(), cached.redirectUri(), authorization,
                tokenEndpoint);
        Instant expiresAt = cached.expiresAtEpochMillis() == null ? null
                : Instant.ofEpochMilli(cached.expiresAtEpochMillis());
        OAuth2AccessToken oldAccessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
                cached.accessToken(), null, expiresAt, Set.of());
        OAuth2RefreshToken refreshToken = new OAuth2RefreshToken(cached.refreshToken(), null);
        OAuth2RefreshTokenGrantRequest grant = new OAuth2RefreshTokenGrantRequest(registration, oldAccessToken,
                refreshToken);
        RestClientRefreshTokenTokenResponseClient client = new RestClientRefreshTokenTokenResponseClient();
        client.setRestClient(tokenRestClient);
        client.addParametersConverter(ignored -> resourceParameter(resource));
        TokenValues values = tokenValues(client.getTokenResponse(grant), cached.refreshToken());
        return new OAuthTokenCache.Entry(cached.requestedResource(), cached.resource(), issuer, cached.clientId(),
                cached.redirectUri(), tokenEndpoint, values.accessToken(), values.refreshToken(),
                values.expiresAtEpochMillis());
    }

    private TokenValues tokenValues(org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse response,
            String previousRefreshToken) {
        OAuth2AccessToken access = response.getAccessToken();
        if (access == null || blank(access.getTokenValue())) {
            throw failed();
        }
        OAuth2RefreshToken refresh = response.getRefreshToken();
        String refreshValue = refresh == null ? previousRefreshToken : refresh.getTokenValue();
        Long expiresAt = access.getExpiresAt() == null ? null : access.getExpiresAt().toEpochMilli();
        return new TokenValues(access.getTokenValue(), refreshValue, expiresAt);
    }

    private ClientRegistration clientRegistration(String clientId, String redirectUri,
            AuthorizationMetadata authorization, String tokenEndpoint) {
        return ClientRegistration.withRegistrationId("veridger-cli")
                .clientId(clientId)
                .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(redirectUri)
                .authorizationUri(authorization.authorizationEndpoint())
                .tokenUri(tokenEndpoint)
                .clientName("Veridger CLI")
                .build();
    }

    private static LinkedMultiValueMap<String, String> resourceParameter(String resource) {
        LinkedMultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
        parameters.add("resource", resource);
        return parameters;
    }

    private boolean isValid(OAuthTokenCache.Entry entry) {
        Long expiresAt = entry.expiresAtEpochMillis();
        try {
            return expiresAt != null && Instant.ofEpochMilli(expiresAt).isAfter(clock.instant().plus(EXPIRY_SKEW));
        } catch (DateTimeException invalid) {
            return false;
        }
    }

    private static boolean sameEndpoint(String left, String right) {
        if (left == null || right == null) {
            return false;
        }
        try {
            return Objects.equals(normalizeUri(left), normalizeUri(right));
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static boolean sameOrigin(String left, String right) {
        URI leftUri = URI.create(left);
        URI rightUri = URI.create(right);
        return Objects.equals(leftUri.getScheme(), rightUri.getScheme())
                && Objects.equals(leftUri.getRawAuthority(), rightUri.getRawAuthority());
    }

    private ResourceMetadata readResourceMetadata(URI resource) throws IOException, InterruptedException {
        URI origin = origin(resource);
        String path = resource.getRawPath();
        URI specific = origin.resolve("/.well-known/oauth-protected-resource"
                + (path == null || path.isBlank() || "/".equals(path) ? "" : path));
        ResourceMetadata metadata = getJson(specific, ResourceMetadata.class);
        if (metadata.authorizationServers() == null || metadata.authorizationServers().isEmpty()) {
            metadata = getJson(origin.resolve("/.well-known/oauth-protected-resource"), ResourceMetadata.class);
        }
        if (metadata.resource() == null || metadata.authorizationServers() == null
                || metadata.authorizationServers().isEmpty()) {
            throw metadataFailed();
        }
        return metadata;
    }

    private AuthorizationMetadata readAuthorizationMetadata(URI resource, ResourceMetadata protectedResource)
            throws IOException, InterruptedException {
        URI resourceOrigin = origin(resource);
        AuthorizationMetadata metadata = getJson(resourceOrigin.resolve("/.well-known/oauth-authorization-server"),
                AuthorizationMetadata.class);
        if (metadata.authorizationEndpoint() == null || metadata.tokenEndpoint() == null
                || metadata.registrationEndpoint() == null) {
            URI issuer = URI.create(protectedResource.authorizationServers().getFirst());
            metadata = getJson(origin(issuer).resolve("/.well-known/oauth-authorization-server"),
                    AuthorizationMetadata.class);
        }
        if (metadata.authorizationEndpoint() == null || metadata.tokenEndpoint() == null
                || metadata.registrationEndpoint() == null) {
            throw metadataFailed();
        }
        return metadata;
    }

    private Registration register(String endpoint, String redirectUri) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("client_name", "Veridger CLI");
        body.put("redirect_uris", List.of(redirectUri));
        body.put("grant_types", List.of("authorization_code", "refresh_token"));
        body.put("response_types", List.of("code"));
        body.put("token_endpoint_auth_method", "none");
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(HTTP_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        HttpResponse<String> response = noRedirectHttp.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw failed();
        }
        Registration registration = json.readValue(response.body(), Registration.class);
        if (registration.clientId() == null || registration.clientId().isBlank()) {
            throw failed();
        }
        return registration;
    }

    private void receive(HttpExchange exchange, String expectedState, CompletableFuture<Callback> completed)
            throws IOException {
        Callback callback = parseQuery(exchange.getRequestURI().getRawQuery());
        boolean valid = Objects.equals(expectedState, callback.state()) && callback.code() != null
                && callback.error() == null;
        byte[] body = messages.get(valid ? "mcp.oauth.done" : "mcp.oauth.failed")
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(valid ? 200 : 400, body.length);
        try (var response = exchange.getResponseBody()) {
            response.write(body);
        }
        completed.complete(valid ? callback : new Callback(null, null, "invalid_callback"));
    }

    private static Callback parseQuery(String query) {
        Map<String, String> values = new LinkedHashMap<>();
        if (query != null) {
            for (String pair : query.split("&")) {
                int split = pair.indexOf('=');
                if (split > 0) {
                    values.put(decode(pair.substring(0, split)), decode(pair.substring(split + 1)));
                }
            }
        }
        return new Callback(values.get("code"), values.get("state"), values.get("error"));
    }

    private <T> T getJson(URI uri, Class<T> type) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(HTTP_TIMEOUT)
                .header("Accept", "application/json").GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw metadataFailed();
        }
        return json.readValue(response.body(), type);
    }

    private static URI origin(URI uri) {
        return URI.create(uri.getScheme() + "://" + uri.getRawAuthority());
    }

    private static String normalizeUri(String value) {
        URI uri = URI.create(value).normalize();
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (!uri.isAbsolute() || scheme == null || host == null || uri.getRawUserInfo() != null
                || uri.getRawFragment() != null) {
            throw metadataFailed();
        }
        scheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw metadataFailed();
        }
        host = host.toLowerCase(Locale.ROOT);
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) {
            host = "[" + host + "]";
        }
        int port = uri.getPort();
        if (("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443)) {
            port = -1;
        }
        StringBuilder normalized = new StringBuilder(scheme).append("://").append(host);
        if (port >= 0) {
            normalized.append(':').append(port);
        }
        String path = uri.getRawPath();
        if (path != null) {
            normalized.append(path);
        }
        if (uri.getRawQuery() != null) {
            normalized.append('?').append(uri.getRawQuery());
        }
        return URI.create(normalized.toString()).toASCIIString();
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private String randomUrl(int bytes) {
        byte[] value = new byte[bytes];
        random.nextBytes(value);
        return URL_ENCODER.encodeToString(value);
    }

    private static void openBrowser(URI authorizationUri) throws IOException {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(authorizationUri);
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static FailureException failed() {
        return new FailureException(ErrorCode.MCP_OAUTH_FAILED);
    }

    private static FailureException metadataFailed() {
        return new FailureException(ErrorCode.MCP_OAUTH_METADATA_FAILED);
    }

    @FunctionalInterface
    interface AuthorizationBrowser {
        void open(URI authorizationUri) throws IOException;
    }

    private record ResourceMetadata(String resource,
            @JsonProperty("authorization_servers") List<String> authorizationServers) {
    }

    private record AuthorizationMetadata(@JsonProperty("issuer") String issuer,
            @JsonProperty("authorization_endpoint") String authorizationEndpoint,
            @JsonProperty("token_endpoint") String tokenEndpoint,
            @JsonProperty("registration_endpoint") String registrationEndpoint,
            @JsonProperty("scopes_supported") List<String> scopesSupported) {
    }

    private record Registration(@JsonProperty("client_id") String clientId) {
    }

    private record Callback(String code, String state, String error) {
    }

    private record TokenValues(String accessToken, String refreshToken, Long expiresAtEpochMillis) {

        @Override
        public String toString() {
            return "TokenValues[redacted]";
        }
    }
}
