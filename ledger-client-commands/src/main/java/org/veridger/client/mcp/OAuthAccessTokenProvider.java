// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.client.mcp;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.awt.AWTError;
import java.awt.Desktop;
import java.awt.HeadlessException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.OAuth2RefreshTokenGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.RestClientRefreshTokenTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.veridger.client.ClientErrorCode;
import org.veridger.client.HttpConnections;
import org.veridger.commandline.CommandCall;
import org.veridger.commandline.FailureException;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.hookclient.WebAddress;
import org.veridger.release.ResponseDeadline;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** OAuth 2.1 Authorization Code + PKCE login and refresh for the standalone CLI. */
@Slf4j
public class OAuthAccessTokenProvider {
    /** How long the product gives one request. */
    static final Duration HTTP_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration LOGIN_TIMEOUT = Duration.ofMinutes(5);
    private static final Duration EXPIRY_SKEW = Duration.ofSeconds(30);
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    /** The most that is read of a metadata document or of the answer to a client registration; a longer body is refused. */
    static final int MAX_RESPONSE_BYTES = 256 * 1024;
    /** The redirects that are followed, one by one and each held to the address rule, to reach a metadata document. */
    static final int MAX_REDIRECTS = 3;

    /**
     * The client with the connections of this process, unless the caller of the command has given others ({@link HttpConnections}). It
     * never follows a redirect by itself: the metadata redirects are followed by {@link #getJson}, address by address.
     */
    private final HttpClient http;
    /** How long one request may take, the whole body of its answer included. */
    private final Duration requestTime;
    private final JsonMapper json;
    private final OAuthTokenCache tokenCache;
    private final OAuthCallbacks callbacks;
    private final AuthorizationBrowser browser;
    private final Clock clock;
    private final SecureRandom random;

    OAuthAccessTokenProvider(JsonMapper json, OAuthTokenCache tokenCache, OAuthCallbacks callbacks,
            AuthorizationBrowser browser, Clock clock, SecureRandom random, Duration requestTime, HttpClient http) {
        this.http = http;
        this.requestTime = requestTime;
        this.json = json;
        this.tokenCache = tokenCache;
        this.callbacks = callbacks;
        this.browser = browser;
        this.clock = clock;
        this.random = random;
    }

    /** The client of a token request. */
    private RestClient tokenClient() {
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(HttpConnections.client(http));
        requestFactory.setReadTimeout(requestTime);
        return RestClient.builder().requestFactory(requestFactory)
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
     * ({@link ClientErrorCode#MCP_OAUTH_METADATA_FAILED}) and a browser sign-in or token request that did not complete
     * ({@link ClientErrorCode#MCP_OAUTH_FAILED}).
     */
    public String login(CommandCall call, URI resource) {
        try {
            String requestedResource = normalizeUri(resource.toASCIIString(), false);
            boolean requireHttps = WebAddress.isRemote(URI.create(requestedResource));
            ResourceMetadata protectedResource;
            AuthorizationMetadata authorization;
            String normalizedResource;
            String issuer;
            String tokenEndpoint;
            try {
                protectedResource = readResourceMetadata(resource, requireHttps);
                authorization = readAuthorizationMetadata(resource, protectedResource, requireHttps);
                normalizedResource = normalizeUri(protectedResource.resource(), requireHttps);
                if (!sameOrigin(requestedResource, normalizedResource)) {
                    throw metadataFailed();
                }
                String declaredIssuer = normalizeUri(protectedResource.authorizationServers().getFirst(), requireHttps);
                issuer = normalizeUri(authorization.issuer() == null ? declaredIssuer : authorization.issuer(),
                        requireHttps);
                if (authorization.issuer() != null && protectedResource.authorizationServers().stream()
                        .map(entry -> normalizeUri(entry, requireHttps)).noneMatch(issuer::equals)) {
                    throw metadataFailed();
                }
                tokenEndpoint = authorization.tokenEndpoint();
            } catch (IOException | JacksonException | IllegalArgumentException unusable) {
                warn(call, "mcp.oauth.warn.metadata", unusable);
                throw metadataFailed();
            }

            try (CacheSession cache = new CacheSession(call, requestedResource, normalizedResource, issuer)) {
                Optional<OAuthTokenCache.Entry> cached = cache.read();
                if (cached.isPresent()) {
                    OAuthTokenCache.Entry entry = cached.orElseThrow();
                    if (sameEndpoint(entry.tokenEndpoint(), tokenEndpoint) && isValid(entry)) {
                        return entry.accessToken();
                    }
                    String refreshTokenValue = entry.refreshToken();
                    if (sameEndpoint(entry.tokenEndpoint(), tokenEndpoint)
                            && refreshTokenValue != null && !refreshTokenValue.isBlank()) {
                        try {
                            OAuthTokenCache.Entry refreshed = refresh(entry, protectedResource.resource(), issuer,
                                    authorization, tokenEndpoint, refreshTokenValue);
                            cache.write(refreshed);
                            return refreshed.accessToken();
                        } catch (OAuth2AuthorizationException rejected) {
                            if (!"invalid_grant".equals(rejected.getError().getErrorCode())) {
                                warn(call, "mcp.oauth.warn.refresh", rejected);
                                throw failed();
                            }
                            cache.invalidate();
                        }
                    }
                }
                OAuthTokenCache.Entry entry = browserLogin(call, protectedResource, authorization, requestedResource,
                        normalizedResource, issuer, tokenEndpoint, requireHttps);
                cache.write(entry);
                return entry.accessToken();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            warn(call, "mcp.oauth.warn.interrupted", interrupted);
            throw failed();
        } catch (IOException | ExecutionException | TimeoutException | OAuth2AuthorizationException
                | RestClientException | JacksonException | IllegalArgumentException
                | SecurityException | UnsupportedOperationException failure) {
            warn(call, "mcp.oauth.warn.failed", failure);
            throw failed();
        }
    }

    /**
     * The cache for one sign-in. When the private storage cannot be used it says so once on the warning channel and then acts
     * as an empty cache that keeps nothing, so the sign-in goes on and no credential is written outside the private folder.
     */
    private final class CacheSession implements AutoCloseable {

        private final CommandCall call;
        private OAuthTokenCache.@Nullable Locked locked;

        CacheSession(CommandCall call, String requestedResource, String resource, String issuer) {
            this.call = call;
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
            call.output().warn(call.messages().get("mcp.oauth.cache.unavailable", tokenCache.directory().toString(), reason));
        }

        /** Releases the lock; the failure to do so, if any, is for the caller to tell. */
        private @Nullable IOException release() {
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

    private OAuthTokenCache.Entry browserLogin(CommandCall call, ResourceMetadata protectedResource,
            AuthorizationMetadata authorization, String requestedResource, String normalizedResource, String issuer,
            String tokenEndpoint, boolean requireHttps)
            throws IOException, InterruptedException, ExecutionException, TimeoutException {
        String redirectUri = callbacks.redirectUri();
        String clientId = register(authorization.registrationEndpoint(), redirectUri);
        String state = randomUrl();
        try (OAuthCallbacks.SignIn signIn = callbacks.open(state, call.messages())) {
            OAuth2AuthorizationRequest.Builder requestBuilder = OAuth2AuthorizationRequest.authorizationCode()
                    .authorizationUri(authorization.authorizationEndpoint())
                    .clientId(clientId)
                    .redirectUri(redirectUri)
                    .state(state)
                    .additionalParameters(parameters -> parameters.put("resource", protectedResource.resource()));
            if (authorization.scopesSupported() != null
                    && authorization.scopesSupported().contains("offline_access")) {
                requestBuilder.scopes(Set.of("offline_access"));
            }
            OAuth2AuthorizationRequestCustomizers.withPkce().accept(requestBuilder);
            OAuth2AuthorizationRequest authorizationRequest = requestBuilder.build();
            String requestAddress = authorizationRequest.getAuthorizationRequestUri();
            URI browserAddress = browserAddress(requestAddress, requireHttps);
            call.output().info(call.messages().get("mcp.oauth.open", requestAddress));
            browser.open(browserAddress);

            OAuthCallbacks.Callback result = signIn.await(LOGIN_TIMEOUT);
            if (!result.succeeded()) {
                throw failed();
            }
            OAuth2AuthorizationResponse authorizationResponse = OAuth2AuthorizationResponse.success(Objects.requireNonNull(result.code()))
                    .redirectUri(redirectUri).state(state).build();
            OAuth2AuthorizationExchange exchange = new OAuth2AuthorizationExchange(authorizationRequest,
                    authorizationResponse);
            OAuth2AuthorizationCodeGrantRequest grant = new OAuth2AuthorizationCodeGrantRequest(
                    clientRegistration(clientId, redirectUri, authorization, tokenEndpoint), exchange);
            RestClientAuthorizationCodeTokenResponseClient client = new RestClientAuthorizationCodeTokenResponseClient();
            client.setRestClient(tokenClient());
            client.addParametersConverter(ignored -> resourceParameter(protectedResource.resource()));
            TokenValues values = tokenValues(client.getTokenResponse(grant), null);
            return new OAuthTokenCache.Entry(requestedResource, normalizedResource, issuer, clientId,
                    redirectUri, tokenEndpoint, values.accessToken(), values.refreshToken(),
                    values.expiresAtEpochMillis());
        }
    }

    private OAuthTokenCache.Entry refresh(OAuthTokenCache.Entry cached, String resource, String issuer,
            AuthorizationMetadata authorization, String tokenEndpoint, String refreshTokenValue) {
        ClientRegistration registration = clientRegistration(cached.clientId(), cached.redirectUri(), authorization,
                tokenEndpoint);
        Long cachedExpiry = cached.expiresAtEpochMillis();
        Instant expiresAt = cachedExpiry == null ? null : Instant.ofEpochMilli(cachedExpiry);
        OAuth2AccessToken oldAccessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
                cached.accessToken(), null, expiresAt, Set.of());
        OAuth2RefreshToken refreshToken = new OAuth2RefreshToken(refreshTokenValue, null);
        OAuth2RefreshTokenGrantRequest grant = new OAuth2RefreshTokenGrantRequest(registration, oldAccessToken,
                refreshToken);
        RestClientRefreshTokenTokenResponseClient client = new RestClientRefreshTokenTokenResponseClient();
        client.setRestClient(tokenClient());
        client.addParametersConverter(ignored -> resourceParameter(resource));
        TokenValues values = tokenValues(client.getTokenResponse(grant), refreshTokenValue);
        return new OAuthTokenCache.Entry(cached.requestedResource(), cached.resource(), issuer, cached.clientId(),
                cached.redirectUri(), tokenEndpoint, values.accessToken(), values.refreshToken(),
                values.expiresAtEpochMillis());
    }

    private TokenValues tokenValues(org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse response,
            @Nullable String previousRefreshToken) {
        OAuth2AccessToken access = response.getAccessToken();
        if (blank(access.getTokenValue())) {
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
        try {
            return Objects.equals(normalizeUri(left), normalizeUri(right));
        } catch (FailureException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean sameOrigin(String left, String right) {
        URI leftUri = URI.create(left);
        URI rightUri = URI.create(right);
        return Objects.equals(leftUri.getScheme(), rightUri.getScheme())
                && Objects.equals(leftUri.getRawAuthority(), rightUri.getRawAuthority());
    }

    private ResourceMetadata readResourceMetadata(URI resource, boolean requireHttps)
            throws IOException, InterruptedException {
        String name = "oauth-protected-resource";
        ResourceDocument document = firstDocument(List.of(wellKnown(name, resource), wellKnown(name, origin(resource))),
                ResourceDocument.class, ResourceDocument::namesAServer, requireHttps);
        if (document.resource() == null || document.authorizationServers() == null) {
            throw metadataFailed();
        }
        return new ResourceMetadata(document.resource(), document.authorizationServers());
    }

    /** The metadata of the first server that the resource names: at the address of the server itself, else beside the resource. */
    private AuthorizationMetadata readAuthorizationMetadata(URI resource, ResourceMetadata protectedResource,
            boolean requireHttps)
            throws IOException, InterruptedException {
        String name = "oauth-authorization-server";
        // a slash at the end of an issuer is no part of the address of its metadata (RFC 8414, 3.1)
        URI issuer = URI.create(StringUtils.trimTrailingCharacter(
                normalizeUri(protectedResource.authorizationServers().getFirst(), requireHttps), '/'));
        return firstDocument(List.of(wellKnown(name, issuer), wellKnown(name, origin(resource)), wellKnown(name, origin(issuer))),
                AuthorizationDocument.class, AuthorizationDocument::isComplete, requireHttps).checked(requireHttps);
    }

    /** The address of a metadata document: its name stands between the host and the path of what it describes (RFC 8414, RFC 9728). */
    private static URI wellKnown(String name, URI described) {
        String path = Objects.requireNonNullElse(described.getRawPath(), "");
        return origin(described).resolve("/.well-known/" + name + ("/".equals(path) ? "" : path));
    }

    /** The first document at these addresses that is there and usable; without one the metadata has failed. */
    private <T> T firstDocument(List<URI> addresses, Class<T> type, Predicate<T> usable, boolean requireHttps)
            throws IOException, InterruptedException {
        for (URI address : new LinkedHashSet<>(addresses)) {
            Optional<T> document = getJson(address, type, requireHttps).filter(usable);
            if (document.isPresent()) {
                return document.orElseThrow();
            }
        }
        throw metadataFailed();
    }

    /** Registers this program as a client and returns the client id that the server gave it. */
    private String register(String endpoint, String redirectUri) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("client_name", "Veridger CLI");
        body.put("redirect_uris", List.of(redirectUri));
        body.put("grant_types", List.of(OAuthGrantType.AUTHORIZATION_CODE.wireValue(),
                OAuthGrantType.REFRESH_TOKEN.wireValue()));
        body.put("response_types", List.of("code"));
        body.put("token_endpoint_auth_method", OAuthClientAuthMethod.NONE.wireValue());
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(requestTime)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        ResponseDeadline deadline = ResponseDeadline.after(requestTime);
        HttpResponse<InputStream> response = HttpConnections.client(http).send(request, HttpResponse.BodyHandlers.ofInputStream());
        RegistrationDocument registration;
        try (InputStream answer = deadline.guard(response.body())) {
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw failed();
            }
            registration = json.readerFor(RegistrationDocument.class).readValue(readCapped(answer));
        }
        // the JSON text null is a well-formed answer without a registration
        if (registration == null || registration.clientId() == null || registration.clientId().isBlank()) {
            throw failed();
        }
        return registration.clientId();
    }

    /**
     * Reads a JSON document. Every address that is asked is held to the address rule ({@link #normalizeUri}), the first one
     * and each one that a redirect names; at most {@link #MAX_REDIRECTS} redirects are followed, and no more than
     * {@link #MAX_RESPONSE_BYTES} of the body are read. The redirects and the body share the time of one request. The JSON text
     * {@code null} is no document. There is nothing only where the server says so ({@code 404}); any other refusal is a failure.
     */
    private <T> Optional<T> getJson(URI uri, Class<T> type, boolean requireHttps) throws IOException, InterruptedException {
        URI current = uri;
        ResponseDeadline deadline = ResponseDeadline.after(requestTime);
        for (int followed = 0; followed <= MAX_REDIRECTS; followed++) {
            HttpRequest request = HttpRequest
                    .newBuilder(URI.create(normalizeUri(current.toASCIIString(), requireHttps)))
                    .timeout(deadline.remaining()).header("Accept", "application/json").GET().build();
            HttpResponse<InputStream> response = HttpConnections.client(http).send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream body = deadline.guard(response.body())) {
                int status = response.statusCode();
                if (status == 404) {
                    return Optional.empty();
                }
                if (!isRedirect(status)) {
                    if (status < 200 || status >= 300) {
                        throw metadataFailed();
                    }
                    T document = json.readerFor(type).readValue(readCapped(body));
                    if (document == null) {
                        throw metadataFailed();
                    }
                    return Optional.of(document);
                }
                current = current.resolve(response.headers().firstValue("Location").orElseThrow(
                        OAuthAccessTokenProvider::metadataFailed));
            }
        }
        throw metadataFailed();
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    /** The body, at most {@link #MAX_RESPONSE_BYTES} of it; a longer one is an {@link IOException}. */
    private static byte[] readCapped(InputStream body) throws IOException {
        byte[] bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
        if (bytes.length > MAX_RESPONSE_BYTES) {
            throw new IOException("the body is longer than " + MAX_RESPONSE_BYTES + " bytes");
        }
        return bytes;
    }

    /**
     * The address that is given to the browser, checked once more before it is opened: {@code https}, or {@code http} for a
     * loopback host. Any other kind of address (a file, a share, a script) is never opened.
     */
    static URI browserAddress(String address) {
        return browserAddress(address, false);
    }

    /**
     * The address that is given to the browser, checked once more before it is opened: {@code https}, or {@code http} for a
     * loopback host (when {@code requireHttps} is true, only {@code https} is allowed so a remote server cannot pivot to
     * plain {@code http} on the client's loopback interface). Any other kind of address (a file, a share, a script) is never
     * opened.
     */
    static URI browserAddress(String address, boolean requireHttps) {
        URI uri = URI.create(address);
        if (!WebAddress.isAllowed(uri) || (requireHttps && !"https".equalsIgnoreCase(uri.getScheme()))) {
            throw metadataFailed();
        }
        return uri;
    }

    private static URI origin(URI uri) {
        return URI.create(uri.getScheme() + "://" + uri.getRawAuthority());
    }

    private static String normalizeUri(String value) {
        return normalizeUri(value, false);
    }

    /**
     * The address in its normal form, or {@link ClientErrorCode#MCP_OAUTH_METADATA_FAILED}: absolute, {@code https} (plain
     * {@code http} for a loopback host only when {@code requireHttps} is false, see {@link WebAddress}), with a host and
     * without user information or a fragment. Every address of the metadata of a server (resource, issuer and every endpoint)
     * and every address that a request goes to is checked with it.
     */
    private static String normalizeUri(@Nullable String value, boolean requireHttps) {
        if (value == null) {
            throw metadataFailed();
        }
        URI uri = URI.create(value).normalize();
        if (!uri.isAbsolute() || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || !WebAddress.isAllowed(uri)) {
            throw metadataFailed();
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (requireHttps && !"https".equals(scheme)) {
            throw metadataFailed();
        }
        String host = uri.getHost().toLowerCase(Locale.ROOT);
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

    private String randomUrl() {
        byte[] value = new byte[32];
        random.nextBytes(value);
        return URL_ENCODER.encodeToString(value);
    }

    /**
     * Opens the browser where this program has a desktop that can ({@link Desktop.Action#BROWSE}). The program that runs the command
     * has none on Linux and macOS, where it was started without a screen; the address is printed in every case.
     */
    static void openBrowser(URI authorizationUri) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(authorizationUri);
            }
        } catch (IOException | HeadlessException | AWTError noDesktop) {
            // the text of the exception can have the address in it
            LOG.debug("The browser could not be opened: {}", exceptionChain(noDesktop));
        }
    }

    private static boolean blank(@Nullable String value) {
        return value == null || value.isBlank();
    }

    /** Tells the kinds of a failure: the texts of its exceptions can have an address or a token in them. */
    private static void warn(CommandCall call, String key, Exception failure) {
        call.output().warn(call.messages().get(key, exceptionChain(failure)));
    }

    private static String exceptionChain(Throwable failure) {
        List<String> chain = new ArrayList<>();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            chain.add(current.getClass().getSimpleName());
        }
        return String.join(" <- ", chain);
    }

    private static FailureException failed() {
        return new FailureException(ClientErrorCode.MCP_OAUTH_FAILED);
    }

    private static FailureException metadataFailed() {
        return new FailureException(ClientErrorCode.MCP_OAUTH_METADATA_FAILED);
    }

    @FunctionalInterface
    interface AuthorizationBrowser {
        void open(URI authorizationUri) throws IOException;
    }

    /** The metadata of the protected resource as the server wrote it: any field can be missing. */
    private record ResourceDocument(@JsonProperty("resource") @Nullable String resource,
            @JsonProperty("authorization_servers") @Nullable List<@Nullable String> authorizationServers) {

        boolean namesAServer() {
            return authorizationServers != null && !authorizationServers.isEmpty();
        }
    }

    /** The metadata of a protected resource that names itself and at least one authorization server. */
    private record ResourceMetadata(String resource, List<@Nullable String> authorizationServers) {
    }

    /** The metadata of the authorization server as the server wrote it: any field can be missing. */
    private record AuthorizationDocument(@JsonProperty("issuer") @Nullable String issuer,
            @JsonProperty("authorization_endpoint") @Nullable String authorizationEndpoint,
            @JsonProperty("token_endpoint") @Nullable String tokenEndpoint,
            @JsonProperty("registration_endpoint") @Nullable String registrationEndpoint,
            @JsonProperty("scopes_supported") @Nullable List<String> scopesSupported) {

        /** Whether the three endpoints that a sign-in needs are there. */
        boolean isComplete() {
            return authorizationEndpoint != null && tokenEndpoint != null && registrationEndpoint != null;
        }

        /**
         * The same metadata with the three endpoints in their normal form, each held to the address rule
         * ({@link OAuthAccessTokenProvider#normalizeUri}), which a missing endpoint does not pass either: nothing is
         * requested from an endpoint, and nothing is opened in the browser, that the rule does not allow.
         */
        AuthorizationMetadata checked(boolean requireHttps) {
            return new AuthorizationMetadata(issuer, normalizeUri(authorizationEndpoint, requireHttps),
                    normalizeUri(tokenEndpoint, requireHttps), normalizeUri(registrationEndpoint, requireHttps),
                    scopesSupported);
        }
    }

    /** The metadata of an authorization server whose endpoints are all there and allowed. */
    private record AuthorizationMetadata(@Nullable String issuer, String authorizationEndpoint, String tokenEndpoint,
            String registrationEndpoint, @Nullable List<String> scopesSupported) {
    }

    /** The answer to the registration of a client as the server wrote it. */
    private record RegistrationDocument(@JsonProperty("client_id") @Nullable String clientId) {
    }

    private record TokenValues(String accessToken, @Nullable String refreshToken, @Nullable Long expiresAtEpochMillis) {

        @Override
        public String toString() {
            return "TokenValues[redacted]";
        }
    }
}
