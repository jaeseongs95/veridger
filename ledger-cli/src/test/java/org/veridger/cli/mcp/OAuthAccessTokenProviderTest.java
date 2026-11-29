// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.cli.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.cli.CliMessages;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.veridger.cli.secret.SystemProcessUser;
import org.veridger.files.FileProtection;
import tools.jackson.databind.json.JsonMapper;

class OAuthAccessTokenProviderTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void persistsAndReusesAValidTokenAcrossProviderInstancesWithPrivateFiles() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            Path home = profile("reuse");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();

            OAuthAccessTokenProvider first = provider(home, output, authorizationRequests, browserCalls);
            OAuthAccessTokenProvider second = provider(home, output, authorizationRequests, browserCalls);
            URI resource = server.endpoint("/mcp");

            assertThat(first.login(resource)).isEqualTo("access-one");
            assertThat(second.login(resource)).isEqualTo("access-one");
            assertThat(server.registrations()).hasSize(1);
            assertThat(server.codeRequests()).hasSize(1);
            assertThat(server.refreshRequests()).isEmpty();
            assertThat(browserCalls).hasValue(1);
            assertThat(server.codeRequests().getFirst()).containsKeys("client_id", "code_verifier", "resource");
            assertPkce(authorizationRequests.getFirst(), server.codeRequests().getFirst());
            assertThat(server.registrationRequests().getFirst()).contains("refresh_token");
            assertThat(output).allSatisfy(line -> {
                assertThat(line).doesNotContain("access-one").doesNotContain("refresh-one");
            });
            assertPrivateCache(home);
        }
    }

    @Test
    void refreshesExpiredAccessAndPersistsRotatedRefreshTokensForLaterProcesses() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(200, token("access-two", "refresh-two", 0));
            server.tokenResponse(200, token("access-three", "refresh-three", 3600));
            Path home = profile("rotation");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");

            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-three");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-three");

            assertThat(server.refreshRequests()).hasSize(2);
            assertThat(server.refreshRequests()).extracting(request -> request.get("refresh_token"))
                    .containsExactly("refresh-one", "refresh-two");
            assertThat(server.registrations()).hasSize(1);
            assertThat(browserCalls).hasValue(1);
        }
    }

    @Test
    void invalidGrantStartsOneFreshBrowserLoginAndUsesTheNewRegistration() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(400, "{\"error\":\"invalid_grant\"}");
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("invalid-grant");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");

            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");

            assertThat(server.refreshRequests()).hasSize(1);
            assertThat(server.registrations()).hasSize(2);
            assertThat(server.codeRequests()).hasSize(2);
            assertThat(browserCalls).hasValue(2);
        }
    }

    @Test
    void transientRefreshFailurePreservesTheRefreshTokenAndDoesNotOpenTheBrowser() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(503, "{\"error\":\"temporarily_unavailable\"}");
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("transient");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");

            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");
            assertThatThrownBy(() -> provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_FAILED));
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");

            assertThat(server.refreshRequests()).extracting(request -> request.get("refresh_token"))
                    .containsExactly("refresh-one", "refresh-one");
            assertThat(server.registrations()).hasSize(1);
            assertThat(browserCalls).hasValue(1);
        }
    }

    @Test
    void simultaneousProviderInstancesSerializeRefreshAndReuseTheRotatedResult() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 0));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            server.tokenDelayMillis = 150;
            Path home = profile("parallel");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");

            OAuthAccessTokenProvider first = provider(home, output, authorizationRequests, browserCalls);
            OAuthAccessTokenProvider second = provider(home, output, authorizationRequests, browserCalls);
            CountDownLatch start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                var firstResult = executor.submit(() -> {
                    start.await();
                    return first.login(resource);
                });
                var secondResult = executor.submit(() -> {
                    start.await();
                    return second.login(resource);
                });
                start.countDown();
                assertThat(firstResult.get(10, TimeUnit.SECONDS)).isEqualTo("access-two");
                assertThat(secondResult.get(10, TimeUnit.SECONDS)).isEqualTo("access-two");
            }

            assertThat(server.refreshRequests()).hasSize(1);
            assertThat(browserCalls).hasValue(1);
        }
    }

    @Test
    void isolatesDifferentRequestPathsEvenWhenTheyShareAResourceMetadataOrigin() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("paths");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            OAuthAccessTokenProvider provider = provider(home, output, authorizationRequests, browserCalls);

            assertThat(provider.login(server.endpoint("/mcp"))).isEqualTo("access-one");
            assertThat(provider.login(server.endpoint("/other"))).isEqualTo("access-two");
            assertThat(server.registrations()).hasSize(2);
            assertThat(browserCalls).hasValue(2);
        }
    }

    @Test
    void rejectsAnotherOriginForgingMetadataForAResourceWithAnExistingCache() throws Exception {
        try (StubOAuthServer trusted = new StubOAuthServer();
                StubOAuthServer forged = new StubOAuthServer()) {
            trusted.tokenResponse(200, token("access-trusted", "refresh-trusted", 3600));
            Path home = profile("forged-origin");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            OAuthAccessTokenProvider provider = provider(home, output, authorizationRequests, browserCalls);
            assertThat(provider.login(trusted.endpoint("/mcp"))).isEqualTo("access-trusted");

            forged.resourceOverride = trusted.origin();
            assertThatThrownBy(() -> provider.login(forged.endpoint("/mcp")))
                    .isInstanceOfSatisfying(FailureException.class,
                            failure -> assertThat(failure.code()).isEqualTo(ErrorCode.MCP_OAUTH_FAILED));
            assertThat(forged.registrations()).isEmpty();
            assertThat(forged.tokenRequests).isEmpty();
            assertThat(browserCalls).hasValue(1);
        }
    }

    @Test
    void corruptCacheEntryFallsBackToAProtectedBrowserLogin() throws Exception {
        try (StubOAuthServer server = new StubOAuthServer()) {
            server.tokenResponse(200, token("access-one", "refresh-one", 3600));
            server.tokenResponse(200, token("access-two", "refresh-two", 3600));
            Path home = profile("corrupt");
            List<String> output = new CopyOnWriteArrayList<>();
            List<Map<String, String>> authorizationRequests = new CopyOnWriteArrayList<>();
            AtomicInteger browserCalls = new AtomicInteger();
            URI resource = server.endpoint("/mcp");
            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-one");

            Path cacheDirectory = cacheDirectory(home);
            Path entry;
            try (var entries = Files.list(cacheDirectory)) {
                entry = entries.filter(path -> path.getFileName().toString().startsWith("token-"))
                        .findFirst().orElseThrow();
            }
            Files.writeString(entry, "corrupt cache record", StandardCharsets.UTF_8);

            assertThat(provider(home, output, authorizationRequests, browserCalls).login(resource))
                    .isEqualTo("access-two");
            assertThat(server.registrations()).hasSize(2);
            assertThat(browserCalls).hasValue(2);
        }
    }

    @Test
    void requestsOfflineAccessOnlyWhenAuthorizationMetadataAdvertisesIt() throws Exception {
        Path supportedHome = profile("offline-supported");
        Path unsupportedHome = profile("offline-unsupported");
        List<String> supportedOutput = new CopyOnWriteArrayList<>();
        List<String> unsupportedOutput = new CopyOnWriteArrayList<>();
        List<Map<String, String>> supportedRequests = new CopyOnWriteArrayList<>();
        List<Map<String, String>> unsupportedRequests = new CopyOnWriteArrayList<>();
        AtomicInteger supportedBrowser = new AtomicInteger();
        AtomicInteger unsupportedBrowser = new AtomicInteger();

        try (StubOAuthServer supported = new StubOAuthServer(List.of("offline_access"));
                StubOAuthServer unsupported = new StubOAuthServer(null)) {
            supported.tokenResponse(200, token("access-supported", "refresh-supported", 3600));
            unsupported.tokenResponse(200, token("access-unsupported", null, 3600));
            provider(supportedHome, supportedOutput, supportedRequests, supportedBrowser)
                    .login(supported.endpoint("/mcp"));
            provider(unsupportedHome, unsupportedOutput, unsupportedRequests, unsupportedBrowser)
                    .login(unsupported.endpoint("/mcp"));

            assertThat(supportedRequests.getFirst().get("scope")).isEqualTo("offline_access");
            assertThat(unsupportedRequests.getFirst()).doesNotContainKey("scope");
        }
    }

    private OAuthAccessTokenProvider provider(Path home, List<String> output,
            List<Map<String, String>> authorizationRequests, AtomicInteger browserCalls) {
        CliMessages messages = mock(CliMessages.class);
        when(messages.get(eq("mcp.oauth.open"), any(String[].class))).thenReturn("Opening authorization page");
        when(messages.get("mcp.oauth.done")).thenReturn("Sign-in complete");
        when(messages.get("mcp.oauth.failed")).thenReturn("Sign-in failed");
        JsonMapper mapper = JsonMapper.builder().build();
        OAuthTokenCache cache = new OAuthTokenCache(mapper, new SystemProcessUser(), cacheDirectory(home));
        return new OAuthAccessTokenProvider(mapper, output::add, messages, cache, authorizationUri -> {
            browserCalls.incrementAndGet();
            Map<String, String> parameters = query(authorizationUri.getRawQuery());
            authorizationRequests.add(parameters);
            URI callback = URI.create(parameters.get("redirect_uri") + "?code="
                    + URLEncoder.encode("one-time-code", StandardCharsets.UTF_8) + "&state="
                    + URLEncoder.encode(parameters.get("state"), StandardCharsets.UTF_8));
            try {
                HttpResponse<Void> response = HttpClient.newHttpClient().send(
                        HttpRequest.newBuilder(callback).timeout(java.time.Duration.ofSeconds(5)).GET().build(),
                        HttpResponse.BodyHandlers.discarding());
                if (response.statusCode() != 200) {
                    throw new IOException("Loopback callback was rejected");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted during loopback callback", interrupted);
            }
        }, Clock.systemUTC());
    }

    private Path profile(String name) throws IOException {
        Path home = temporaryDirectory.resolve(name);
        Files.createDirectory(home);
        return home;
    }

    private static Path cacheDirectory(Path home) {
        return home.resolve(".veridger").resolve("oauth");
    }

    private static void assertPrivateCache(Path home) throws IOException {
        Path cacheDirectory = cacheDirectory(home);
        SystemProcessUser processUser = new SystemProcessUser();
        FileProtection protection = FileProtection.select(cacheDirectory.getFileSystem(), fileSystem ->
                        new FileProtection.Acl(processUser.current(fileSystem)))
                .orElseThrow();
        assertThat(Files.isDirectory(cacheDirectory, LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(protection.openExposure(cacheDirectory)).isEmpty();
        try (var entries = Files.list(cacheDirectory)) {
            List<Path> paths = entries.toList();
            assertThat(paths).isNotEmpty();
            for (Path path : paths) {
                assertThat(Files.isSymbolicLink(path)).isFalse();
                assertThat(protection.openExposure(path)).isEmpty();
                assertThat(Files.getOwner(path, LinkOption.NOFOLLOW_LINKS))
                        .isEqualTo(processUser.current(path.getFileSystem()));
            }
        }
    }

    private static void assertPkce(Map<String, String> authorization, Map<String, String> tokenRequest)
            throws Exception {
        assertThat(authorization.get("code_challenge_method")).isEqualTo("S256");
        String verifier = tokenRequest.get("code_verifier");
        String expected = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        assertThat(authorization.get("code_challenge")).isEqualTo(expected);
    }

    private static String token(String accessToken, String refreshToken, long expiresInSeconds) {
        String refresh = refreshToken == null ? "" : ",\"refresh_token\":\"" + refreshToken + "\"";
        return "{\"access_token\":\"" + accessToken + "\",\"token_type\":\"Bearer\",\"expires_in\":"
                + expiresInSeconds + refresh + "}";
    }

    private static Map<String, String> query(String query) {
        Map<String, String> values = new java.util.LinkedHashMap<>();
        if (query == null) {
            return values;
        }
        for (String pair : query.split("&")) {
            int split = pair.indexOf('=');
            if (split > 0) {
                values.put(URLDecoder.decode(pair.substring(0, split), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(split + 1), StandardCharsets.UTF_8));
            }
        }
        return values;
    }

    private record TokenResponse(int status, String body) {
    }

    private static final class StubOAuthServer implements AutoCloseable {

        private final HttpServer server;
        private final List<String> registrationRequests = new CopyOnWriteArrayList<>();
        private final List<Map<String, String>> tokenRequests = new CopyOnWriteArrayList<>();
        private final ConcurrentLinkedQueue<TokenResponse> tokenResponses = new ConcurrentLinkedQueue<>();
        private final List<String> scopesSupported;
        private volatile String resourceOverride;
        private volatile long tokenDelayMillis;
        private final AtomicInteger clientSequence = new AtomicInteger();

        private StubOAuthServer() throws IOException {
            this(null);
        }

        private StubOAuthServer(List<String> scopesSupported) throws IOException {
            this.scopesSupported = scopesSupported;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        URI endpoint(String path) {
            return URI.create(origin() + path);
        }

        String origin() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void tokenResponse(int status, String body) {
            tokenResponses.add(new TokenResponse(status, body));
        }

        List<String> registrations() {
            return registrationRequests;
        }

        List<String> registrationRequests() {
            return registrationRequests;
        }

        List<Map<String, String>> codeRequests() {
            return tokenRequests.stream().filter(request -> "authorization_code".equals(request.get("grant_type")))
                    .toList();
        }

        List<Map<String, String>> refreshRequests() {
            return tokenRequests.stream().filter(request -> "refresh_token".equals(request.get("grant_type")))
                    .toList();
        }

        private void handle(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            if (path.contains("oauth-protected-resource")) {
                String resource = resourceOverride == null ? origin() : resourceOverride;
                respond(exchange, 200, "{\"resource\":\"" + resource + "\",\"authorization_servers\":[\""
                        + origin() + "\"]}");
            } else if (path.endsWith("oauth-authorization-server")) {
                String scopes = scopesSupported == null ? "" : ",\"scopes_supported\":[\""
                        + String.join("\",\"", scopesSupported) + "\"]";
                respond(exchange, 200, "{\"issuer\":\"" + origin() + "\",\"authorization_endpoint\":\""
                        + origin() + "/authorize\",\"token_endpoint\":\"" + origin()
                        + "/token\",\"registration_endpoint\":\"" + origin() + "/register\"" + scopes + "}");
            } else if ("/register".equals(path)) {
                registrationRequests.add(StandardCharsets.UTF_8.decode(
                        ByteBuffer.wrap(exchange.getRequestBody().readAllBytes())).toString());
                String clientId = "client-" + clientSequence.incrementAndGet();
                respond(exchange, 201, "{\"client_id\":\"" + clientId + "\"}");
            } else if ("/token".equals(path)) {
                tokenRequests.add(form(StandardCharsets.UTF_8.decode(
                        ByteBuffer.wrap(exchange.getRequestBody().readAllBytes())).toString()));
                TokenResponse response = tokenResponses.poll();
                if (tokenDelayMillis > 0) {
                    try {
                        Thread.sleep(tokenDelayMillis);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Token endpoint interrupted", interrupted);
                    }
                }
                if (response == null) {
                    respond(exchange, 500, "{\"error\":\"server_error\"}");
                } else {
                    respond(exchange, response.status(), response.body());
                }
            } else {
                respond(exchange, 404, "{}");
            }
        }

        private static Map<String, String> form(String encoded) {
            return query(encoded);
        }

        private static void respond(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            try (var response = exchange.getResponseBody()) {
                response.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
