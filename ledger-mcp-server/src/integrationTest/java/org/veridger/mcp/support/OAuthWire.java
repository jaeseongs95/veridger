// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.TestHttp;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * HTTP to the OAuth endpoints as a client sees them: any method, any content type, and an answer that is compared as a
 * whole. The headers of the transport (the date, the framing of the body, the compression) are no part of an answer.
 */
public final class OAuthWire {

    public static final String FORM = "application/x-www-form-urlencoded";
    public static final String JSON = "application/json";

    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    private static final Set<String> TRANSPORT = Set.of("date", "content-length", "transfer-encoding", "connection",
            "keep-alive", "vary", ":status");

    /** What the server answered. */
    public record Answer(int status, Map<String, String> headers, String body) {
    }

    private final TestHttp client = new TestHttp(TIMEOUT);
    private final JsonMapper json;
    private final String base;

    public OAuthWire(int port, JsonMapper json) {
        this.base = "http://127.0.0.1:" + port;
        this.json = json;
    }

    /** The headers that Spring Security puts on every answer, with the ones given. */
    public static Map<String, String> headers(String... more) {
        Map<String, String> headers = new TreeMap<>(Map.of("x-content-type-options", "nosniff",
                "x-frame-options", "DENY", "x-xss-protection", "0"));
        for (int i = 0; i < more.length; i += 2) {
            headers.put(more[i], more[i + 1]);
        }
        return headers;
    }

    /** The headers of an answer that no handler gave a cache rule of its own. */
    public static Map<String, String> uncached(String... more) {
        Map<String, String> headers = headers("cache-control", "no-cache, no-store, max-age=0, must-revalidate",
                "pragma", "no-cache", "expires", "0");
        headers.putAll(headers(more));
        return headers;
    }

    /** The headers of an answer of the token, revocation and registration endpoints. */
    public static Map<String, String> noStore(String... more) {
        Map<String, String> headers = headers("cache-control", "no-store", "pragma", "no-cache");
        headers.putAll(headers(more));
        return headers;
    }

    /** The answer, whole: the status, every header and the body as JSON ({@code null}: no body). */
    public void expect(Answer answer, int status, Map<String, String> headers, @Nullable String body) {
        assertThat(answer.status()).as(answer.body()).isEqualTo(status);
        assertThat(answer.headers()).isEqualTo(headers);
        if (body == null) {
            assertThat(answer.body()).isEmpty();
        } else {
            assertThat(json.readTree(answer.body())).isEqualTo(json.readTree(body));
        }
    }

    /** An OAuth error answer (RFC 6749 section 5.2). */
    public void expectError(Answer answer, int status, String error) {
        expect(answer, status, noStore("content-type", JSON), "{\"error\":\"" + error + "\"}");
    }

    /** A refusal of the security chain: the error document of the server, whose time is the one member left aside. */
    public void expectForbidden(Answer answer, String path) {
        assertThat(answer.status()).as(answer.body()).isEqualTo(403);
        assertThat(answer.headers()).isEqualTo(uncached("content-type", JSON));
        Map<?, ?> document = json.readValue(answer.body(), Map.class);
        assertThat(document.keySet().stream().map(String::valueOf))
                .containsExactlyInAnyOrder("timestamp", "status", "error", "path");
        assertThat(document.get("status")).isEqualTo(403);
        assertThat(document.get("error")).isEqualTo("Forbidden");
        assertThat(document.get("path")).isEqualTo(path);
    }

    public JsonNode tree(Answer answer) {
        return json.readTree(answer.body());
    }

    public static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                        + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    public static String basic(String clientId, String secret) {
        return "Basic " + Base64.getEncoder()
                .encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
    }

    public Answer get(String path, String... headers) {
        return send("GET", path, null, null, headers);
    }

    public Answer post(String path, Map<String, String> fields, String... headers) {
        return send("POST", path, FORM, form(fields), headers);
    }

    public CompletableFuture<Answer> postAsync(String path, Map<String, String> fields) {
        return client.sendAsync(request("POST", path, FORM, form(fields))).thenApply(OAuthWire::answer);
    }

    public Answer send(String method, String path, @Nullable String contentType, @Nullable String body,
            String... headers) {
        return send(request(method, path, contentType, body, headers));
    }

    /** The body with {@code Transfer-Encoding: chunked}. */
    public Answer sendChunked(String path, String contentType, String body) {
        return send(request("POST", path, contentType, null).chunkedBody(body));
    }

    private TestHttp.Request request(String method, String path, @Nullable String contentType, @Nullable String body,
            String... headers) {
        TestHttp.Request request = TestHttp.Request.of(method, URI.create(base + path));
        if (body != null) {
            request = request.body(body);
        }
        if (contentType != null) {
            request = request.header("Content-Type", contentType);
        }
        for (int i = 0; i < headers.length; i += 2) {
            request = request.header(headers[i], headers[i + 1]);
        }
        return request;
    }

    private Answer send(TestHttp.Request request) {
        try {
            return answer(client.send(request));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for " + request.uri(), failure);
        }
    }

    private static Answer answer(TestHttp.Reply response) {
        Map<String, String> headers = new TreeMap<>();
        response.headers().map().forEach((name, values) -> {
            String header = name.toLowerCase(Locale.ROOT);
            if (!TRANSPORT.contains(header)) {
                headers.put(header, String.join(", ", List.copyOf(values)));
            }
        });
        return new Answer(response.status(), headers, response.text());
    }
}
