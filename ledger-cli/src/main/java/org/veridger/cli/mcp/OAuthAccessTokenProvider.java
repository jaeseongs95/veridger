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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.veridger.cli.CliMessages;
import org.veridger.cli.CliOutput;
import org.veridger.cli.ErrorCode;
import org.veridger.cli.FailureException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** OAuth 2.1 Authorization Code + PKCE login for a standalone CLI talking to an OAuth-protected MCP resource. */
@Component
public class OAuthAccessTokenProvider {

    private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(20);
    private static final Duration LOGIN_TIMEOUT = Duration.ofMinutes(5);
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final JsonMapper json;
    private final CliOutput output;
    private final CliMessages messages;
    private final SecureRandom random = new SecureRandom();

    OAuthAccessTokenProvider(JsonMapper json, CliOutput output, CliMessages messages) {
        this.json = json;
        this.output = output;
        this.messages = messages;
    }

    /** Discovers the resource and authorization server, opens the owner browser, and returns only the access token. */
    public String login(URI resource) {
        HttpServer callback = null;
        try {
            ResourceMetadata protectedResource = readResourceMetadata(resource);
            AuthorizationMetadata authorization = readAuthorizationMetadata(resource, protectedResource);
            callback = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            String redirectUri = "http://127.0.0.1:" + callback.getAddress().getPort() + "/oauth/callback";
            Registration registration = register(authorization.registrationEndpoint(), redirectUri);
            String verifier = randomUrl(64);
            String state = randomUrl(32);
            CompletableFuture<Callback> completed = new CompletableFuture<>();
            callback.createContext("/oauth/callback", exchange -> receive(exchange, state, completed));
            callback.start();
            URI authorizationUri = authorizationUri(authorization.authorizationEndpoint(), registration.clientId(),
                    redirectUri, verifier, state, protectedResource.resource());
            output.info(messages.get("mcp.oauth.open", authorizationUri.toASCIIString()));
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(authorizationUri);
            }
            Callback result = completed.get(LOGIN_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (result.error() != null) {
                throw failed();
            }
            return exchange(authorization.tokenEndpoint(), registration.clientId(), redirectUri, verifier,
                    result.code(), protectedResource.resource());
        } catch (FailureException failure) {
            throw failure;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw failed();
        } catch (TimeoutException timeout) {
            throw failed();
        } catch (IOException | JacksonException | java.util.concurrent.ExecutionException failure) {
            throw failed();
        } finally {
            if (callback != null) {
                callback.stop(0);
            }
        }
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
            throw failed();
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
            throw failed();
        }
        return metadata;
    }

    private Registration register(String endpoint, String redirectUri) throws IOException, InterruptedException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("client_name", "Veridger CLI");
        body.put("redirect_uris", java.util.List.of(redirectUri));
        body.put("grant_types", java.util.List.of("authorization_code"));
        body.put("response_types", java.util.List.of("code"));
        body.put("token_endpoint_auth_method", "none");
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(HTTP_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw failed();
        }
        Registration registration = json.readValue(response.body(), Registration.class);
        if (registration.clientId() == null || registration.clientId().isBlank()) {
            throw failed();
        }
        return registration;
    }

    private String exchange(String endpoint, String clientId, String redirectUri, String verifier, String code,
            String resource) throws IOException, InterruptedException {
        String body = form(Map.of(
                "grant_type", "authorization_code",
                "client_id", clientId,
                "redirect_uri", redirectUri,
                "code", code,
                "code_verifier", verifier,
                "resource", resource));
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(HTTP_TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw failed();
        }
        Token token = json.readValue(response.body(), Token.class);
        if (token.accessToken() == null || token.accessToken().isBlank()) {
            throw failed();
        }
        return token.accessToken();
    }

    private URI authorizationUri(String endpoint, String clientId, String redirectUri, String verifier, String state,
            String resource) {
        String challenge;
        try {
            challenge = URL_ENCODER.encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
        return URI.create(endpoint + "?" + form(Map.of(
                "response_type", "code",
                "client_id", clientId,
                "redirect_uri", redirectUri,
                "code_challenge", challenge,
                "code_challenge_method", "S256",
                "state", state,
                "resource", resource)));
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
            throw failed();
        }
        return json.readValue(response.body(), type);
    }

    private static URI origin(URI uri) {
        return URI.create(uri.getScheme() + "://" + uri.getRawAuthority());
    }

    private static String form(Map<String, String> values) {
        return values.entrySet().stream().map(entry -> encode(entry.getKey()) + "=" + encode(entry.getValue()))
                .collect(java.util.stream.Collectors.joining("&"));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String decode(String value) {
        return URLDecoder.decode(value, StandardCharsets.UTF_8);
    }

    private String randomUrl(int bytes) {
        byte[] value = new byte[bytes];
        random.nextBytes(value);
        return URL_ENCODER.encodeToString(value);
    }

    private static FailureException failed() {
        return new FailureException(ErrorCode.MCP_OAUTH_FAILED);
    }

    private record ResourceMetadata(String resource,
            @JsonProperty("authorization_servers") java.util.List<String> authorizationServers) {
    }

    private record AuthorizationMetadata(@JsonProperty("authorization_endpoint") String authorizationEndpoint,
            @JsonProperty("token_endpoint") String tokenEndpoint,
            @JsonProperty("registration_endpoint") String registrationEndpoint) {
    }

    private record Registration(@JsonProperty("client_id") String clientId) {
    }

    private record Token(@JsonProperty("access_token") String accessToken) {
    }

    private record Callback(String code, String state, String error) {
    }
}
