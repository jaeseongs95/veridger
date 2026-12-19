// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Plain HTTP to the running admin (the JDK {@code HttpClient}, redirects not followed, cookies kept by the test) for the
 * cases that are about HTTP itself: the attributes of the session cookie, the Host header, the forwarding headers, the
 * path of a request.
 */
public final class RealHttp {

    private static final Pattern CSRF_FIELD = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");
    private static final HttpClient DEFAULT_CLIENT = clientBuilder().build();
    private static final ConcurrentMap<InetAddress, HttpClient> BOUND_CLIENTS = new ConcurrentHashMap<>();
    public static final String SESSION_COOKIE = "LEDGER_ADMIN_SESSION";

    /** What the server answered. */
    public record Reply(int status, java.net.http.HttpHeaders headers, String body) {

        public Optional<String> header(String name) {
            return headers.firstValue(name);
        }

        /** The {@code Set-Cookie} line of the session cookie, if the answer sets one. */
        public Optional<String> sessionCookieLine() {
            return headers.allValues("Set-Cookie").stream().filter(line -> line.startsWith(SESSION_COOKIE + "=")).findFirst();
        }

        /** The id in the session cookie that this answer sets. */
        public Optional<String> sessionId() {
            return sessionCookieLine().map(line -> line.substring(SESSION_COOKIE.length() + 1, line.indexOf(';')));
        }

        public String csrf() {
            Matcher matcher = CSRF_FIELD.matcher(body);
            if (!matcher.find()) {
                throw new AssertionError("no CSRF field in the body");
            }
            return matcher.group(1);
        }
    }

    private final HttpClient client;
    private final int port;

    public RealHttp(int port) {
        this(port, null);
    }

    /**
     * @param from the local address the requests are sent from (the peer address the server sees); null: the system
     *             chooses (127.0.0.1 for a request to 127.0.0.1)
     */
    public RealHttp(int port, @Nullable InetAddress from) {
        this.port = port;
        this.client = from == null ? DEFAULT_CLIENT : BOUND_CLIENTS.computeIfAbsent(from, RealHttp::newClient);
    }

    private static HttpClient newClient(InetAddress from) {
        return clientBuilder().localAddress(from).build();
    }

    private static HttpClient.Builder clientBuilder() {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(10));
    }

    public int port() {
        return port;
    }

    public Reply get(String target, String... headers) {
        return send(request(target, headers).GET().build());
    }

    public Reply postForm(String target, String body, String... headers) {
        return send(request(target, headers).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build());
    }

    /** A form post whose length is not declared: the body goes in chunks (a proxy that streams the body does this). */
    public Reply postFormChunked(String target, String body, String... headers) {
        return send(request(target, headers).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofString(body,
                        StandardCharsets.UTF_8))).build());
    }

    private HttpRequest.Builder request(String target, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + target))
                .timeout(Duration.ofSeconds(30));
        for (int i = 0; i < headers.length; i += 2) {
            request.header(headers[i], headers[i + 1]);
        }
        return request;
    }

    private Reply send(HttpRequest request) {
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Reply(response.statusCode(), response.headers(), response.body());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the admin", e);
        }
    }

    /** A cookie header for a session id. */
    public static String cookie(String sessionId) {
        return SESSION_COOKIE + "=" + sessionId;
    }

    /**
     * Asserts that the sign-in {@code login}, sent with the session {@code before}, gave a new session id (fixation): it
     * redirects, its cookie is HttpOnly and SameSite=Strict, the new id is a session and the old one is not any more.
     */
    public void assertSessionRenewed(Reply login, String before) {
        String after = login.sessionId().orElseThrow();
        assertThat(login.status()).isEqualTo(302);
        assertThat(after).isNotEqualTo(before);
        assertThat(login.sessionCookieLine().orElseThrow()).contains("HttpOnly").contains("SameSite=Strict");
        assertThat(get("/api/session", "Cookie", cookie(after), "Accept", "application/json").status()).isEqualTo(200);
        assertThat(get("/api/session", "Cookie", cookie(before), "Accept", "application/json").status())
                .as("the session id from before the sign-in is not a session any more").isEqualTo(401);
    }

    /**
     * Signs in with the one-time code of the owner's shell over the form of the login page, the way a browser does; returns the
     * session id after the sign-in (the session of the enrolment account).
     */
    public String signIn(String code) {
        Reply page = get("/login");
        String before = page.sessionId().orElseThrow();
        Reply login = postForm("/login/ott", "token=" + code + "&_csrf=" + page.csrf(), "Cookie", cookie(before));
        if (login.status() != 302) {
            throw new AssertionError("the sign-in answered " + login.status());
        }
        return login.sessionId().orElseThrow();
    }

}
