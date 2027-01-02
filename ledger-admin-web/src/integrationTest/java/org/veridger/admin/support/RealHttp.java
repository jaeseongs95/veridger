// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.URI;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.jspecify.annotations.Nullable;
import org.veridger.testing.TestHttp;

/**
 * Plain HTTP to the running admin ({@link TestHttp}, redirects not followed, cookies kept by the test) for the
 * cases that are about HTTP itself: the attributes of the session cookie, the Host header, the forwarding headers, the
 * path of a request.
 */
public final class RealHttp {

    // ends only a request that is stuck, not one of a busy runner; the job of the CI is the last bound. Before the clients, which use it.
    private static final Duration STUCK = Duration.ofMinutes(5);
    private static final TestHttp DEFAULT_CLIENT = new TestHttp(STUCK);
    private static final ConcurrentMap<InetAddress, TestHttp> BOUND_CLIENTS = new ConcurrentHashMap<>();
    public static final String SESSION_COOKIE = "LEDGER_ADMIN_SESSION";

    /** What the server answered. */
    public record Reply(int status, TestHttp.Headers headers, String body) {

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

        /** The CSRF token of the page that the body starts. */
        public String csrf() {
            return Page.ofDocument(body).csrf();
        }
    }

    private final TestHttp client;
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

    private static TestHttp newClient(InetAddress from) {
        return new TestHttp(STUCK, from);
    }

    public Reply get(String target, String... headers) {
        return send(request("GET", target, headers));
    }

    public Reply postForm(String target, String body, String... headers) {
        return send(request("POST", target, headers).header("Content-Type", "application/x-www-form-urlencoded")
                .body(body));
    }

    public Reply putForm(String target, String body, String... headers) {
        return send(request("PUT", target, headers).header("Content-Type", "application/x-www-form-urlencoded")
                .body(body));
    }

    /** A form post whose length is not declared: the body goes in chunks (a proxy that streams the body does this). */
    public Reply postFormChunked(String target, String body, String... headers) {
        return send(request("POST", target, headers).header("Content-Type", "application/x-www-form-urlencoded")
                .chunkedBody(body));
    }

    private TestHttp.Request request(String method, String target, String... headers) {
        TestHttp.Request request = TestHttp.Request.of(method, URI.create("http://127.0.0.1:" + port + target));
        for (int i = 0; i < headers.length; i += 2) {
            request = request.header(headers[i], headers[i + 1]);
        }
        return request;
    }

    private Reply send(TestHttp.Request request) {
        try {
            TestHttp.Reply response = client.send(request);
            return new Reply(response.status(), response.headers(), response.text());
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
     * redirects, its cookie is HttpOnly and SameSite=Strict, the new id is a session and the old one is no longer one.
     */
    public void assertSessionRenewed(Reply login, String before) {
        String after = login.sessionId().orElseThrow();
        assertThat(login.status()).isEqualTo(302);
        assertThat(after).isNotEqualTo(before);
        assertThat(login.sessionCookieLine().orElseThrow()).contains("HttpOnly").contains("SameSite=Strict");
        assertThat(get("/api/session", "Cookie", cookie(after), "Accept", "application/json").status()).isEqualTo(200);
        assertThat(get("/api/session", "Cookie", cookie(before), "Accept", "application/json").status())
                .as("the session id from before the sign-in is no longer a session").isEqualTo(401);
    }

    /**
     * Signs in with the one-time code of the owner's shell over the form of the login page, the way a browser does. The
     * answer is the session id after the sign-in (the session of the enrolment account).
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
