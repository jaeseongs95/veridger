// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.admin.support.AdminServerTest;
import org.veridger.admin.support.AdminTestSettings;
import org.veridger.admin.support.RealHttp;
import org.veridger.admin.support.RealHttp.Reply;
import org.veridger.testplatform.database.TestSql;

/**
 * The redirect that sends the owner's decision back to the client ({@code GET /oauth/complete}), over HTTP: the status,
 * the headers and what the client reads out of the {@code Location}. The parameters are compared as the client decodes
 * them (form encoding, RFC 6749 appendix B), not as characters.
 */
@VeridgerKind("INT")
@AdminServerTest
class OAuthCompletionContractTest {

    private static final String OWNER = "token:owner";
    private static final String CALLBACK = "http://127.0.0.1:54390/oauth/callback";

    /**
     * Every header of the redirect but {@code Location}: the ones the security chain of the console puts on an
     * answer.
     */
    private static final Map<String, String> HEADERS = Map.of(
            "cache-control", "no-cache, no-store, max-age=0, must-revalidate",
            "pragma", "no-cache",
            "expires", "0",
            "content-security-policy", "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
                    + "font-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'self'; "
                    + "base-uri 'none'; object-src 'none'",
            "permissions-policy", "camera=(), microphone=(), geolocation=()",
            "referrer-policy", "no-referrer",
            "x-content-type-options", "nosniff",
            "x-frame-options", "DENY",
            "x-xss-protection", "0");

    /** Ids far above the ones the counter of the server gives out. */
    private static final AtomicLong CODE_ID = new AtomicLong(2_000_000);

    @LocalServerPort
    private int port;

    private final TestSql jdbc;
    private final Clock clock;

    OAuthCompletionContractTest(TestSql jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    private static Stream<Arguments> requests() {
        return Stream.of(
                arguments(CALLBACK, "plain-state"),
                arguments(CALLBACK, "a b+c%20d"),
                arguments(CALLBACK, "x&code=other#f=1?"),
                arguments(CALLBACK, "상태 \"<'>\\"),
                arguments(CALLBACK, null),
                arguments(CALLBACK + "?tenant=a%20b&empty=", "s t"),
                arguments("http://127.0.0.1:54390/a%20b/%ED%95%9C", "s"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10722")
    @ParameterizedTest(name = "{0} state={1}")
    @MethodSource("requests")
    @DisplayName("An approval redirects with a new code and the state the client sent, keeping the query of "
            + "its redirect URI")
    void approvalRedirect(String redirectUri, @Nullable String state) {
        RealHttp http = new RealHttp(port);
        String session = signIn(http);
        String handoff = handoff(client(redirectUri), redirectUri, state);

        Reply reply = http.get("/oauth/complete?handoff=" + handoff, "Cookie", RealHttp.cookie(session));

        Map<String, String> parameters = redirected(reply, redirectUri);
        String code = parameters.remove("code");
        assertThat(code).matches("[A-Za-z0-9_-]{43}");
        assertThat(parameters.remove("state")).isEqualTo(state);
        assertThat(parameters).isEmpty();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM oauth_auth_code WHERE code_hash = :hash").param("hash", sha256(code))
                .query(Long.class).single()).isEqualTo(1);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10723")
    @ParameterizedTest(name = "{0} state={1}")
    @MethodSource("requests")
    @DisplayName("A denial redirects with error=access_denied and the state the client sent, and no code")
    void denialRedirect(String redirectUri, @Nullable String state) {
        RealHttp http = new RealHttp(port);
        String session = signIn(http);

        String target = "/oauth/complete?denied=true&client_id=" + client(redirectUri) + "&redirect_uri="
                + encode(redirectUri) + (state == null ? "" : "&state=" + encode(state));
        Reply reply = http.get(target, "Cookie", RealHttp.cookie(session));

        Map<String, String> parameters = redirected(reply, redirectUri);
        assertThat(parameters.remove("error")).isEqualTo("access_denied");
        assertThat(parameters.remove("state")).isEqualTo(state);
        assertThat(parameters).isEmpty();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10724")
    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:54390/café", "http://127.0.0.1:54390/cafe\u0301",
            "http://127.0.0.1:54390/콜백", "http://127.0.0.1:54390/cb?from=한글", "http://127.0.0.1:54390/%ED%95%9C/글",
            "http://127.0.0.1:54390/😀", "https://xn--bj0bj06e.example/콜백"})
    @DisplayName("A redirect URI outside ASCII is written into Location percent-encoded and reads as the registered one")
    void redirectUriOutsideAscii(String redirectUri) {
        RealHttp http = new RealHttp(port);
        String session = signIn(http);
        String clientId = client(redirectUri);
        String handoff = handoff(clientId, redirectUri, "s");

        Reply approved = http.get("/oauth/complete?handoff=" + handoff, "Cookie", RealHttp.cookie(session));
        Reply denied = http.get("/oauth/complete?denied=true&client_id=" + clientId + "&redirect_uri="
                + encode(redirectUri) + "&state=s", "Cookie", RealHttp.cookie(session));

        URI registered = URI.create(redirectUri);
        for (Reply reply : List.of(approved, denied)) {
            assertThat(reply.status()).as(reply.body()).isEqualTo(302);
            String location = reply.headers().firstValue("location").orElseThrow();
            assertThat(location).matches("\\p{ASCII}+").doesNotContain("%25");
            URI sent = URI.create(location);
            assertThat(sent.getScheme()).isEqualTo(registered.getScheme());
            assertThat(sent.getRawAuthority()).isEqualTo(registered.getRawAuthority());
            assertThat(sent.getPath()).isEqualTo(registered.getPath());
            if (registered.getQuery() != null) {
                assertThat(sent.getQuery()).startsWith(registered.getQuery() + "&");
            }
        }
        // what is stored, and so what the token request is compared with, is what was registered
        assertThat(jdbc.sql("SELECT redirect_uri FROM oauth_auth_code WHERE handoff_hash = :hash")
                .param("hash", sha256(handoff)).query(String.class).single()).isEqualTo(redirectUri);
    }

    /** The parameters that the redirect adds to the redirect URI, after the status, the headers and the empty body. */
    private Map<String, String> redirected(Reply reply, String redirectUri) {
        assertThat(reply.status()).as(reply.body()).isEqualTo(302);
        assertThat(reply.body()).isEmpty();
        Map<String, String> headers = headers(reply);
        String location = headers.remove("location");
        assertThat(headers).isEqualTo(HEADERS);
        assertThat(location).startsWith(redirectUri + (redirectUri.contains("?") ? "&" : "?"));
        Map<String, String> parameters = new LinkedHashMap<>();
        for (String pair : URI.create(location).getRawQuery().split("&")) {
            int equals = pair.indexOf('=');
            parameters.put(URLDecoder.decode(pair.substring(0, equals), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
        }
        if (redirectUri.contains("?")) {
            assertThat(parameters.remove("tenant")).isEqualTo("a b");
            assertThat(parameters.remove("empty")).isEmpty();
        }
        return parameters;
    }

    /** The headers of the answer without the ones of the transport. */
    private static Map<String, String> headers(Reply reply) {
        Map<String, String> headers = new TreeMap<>();
        reply.headers().map().forEach((name, values) -> headers.put(name.toLowerCase(Locale.ROOT),
                String.join(", ", values)));
        headers.keySet().removeAll(Set.of("date", "connection", "keep-alive", "content-length", "transfer-encoding",
                "vary", ":status"));
        return headers;
    }

    private static String signIn(RealHttp http) {
        Reply page = http.get("/login");
        Reply login = http.postForm("/login",
                "username=owner&token=" + AdminTestSettings.TOKEN + "&_csrf=" + page.csrf(), "Cookie",
                RealHttp.cookie(page.sessionId().orElseThrow()));
        assertThat(login.status()).isEqualTo(302);
        return login.sessionId().orElseThrow();
    }

    private String client(String redirectUri) {
        String clientId = "oc_completion-" + UUID.randomUUID();
        jdbc.sql("INSERT INTO oauth_client (client_id, client_name, redirect_uris_json, reg_kind, auth_method, "
                + "created_at, created_by) VALUES (:id, 'Completion', :uris, 'MANUAL', 'NONE', :now, :owner)")
                .param("id", clientId)
                .param("uris", "[\"" + redirectUri + "\"]")
                .param("now", now())
                .param("owner", OWNER)
                .update();
        return clientId;
    }

    /** A decision of the owner that waits to be sent back, as the consent form leaves it. */
    private String handoff(String clientId, String redirectUri, @Nullable String state) {
        String handoff = "handoff-" + UUID.randomUUID();
        jdbc.sql("INSERT INTO oauth_auth_code (id, handoff_hash, client_id, author_id, owner_identity, redirect_uri, "
                + "client_state, code_challenge, resource_uri, granted_scopes, issued_at, handoff_expires_at, "
                + "expires_at) VALUES (:id, :handoff, :client, 'oauth:completion', :owner, :redirect, :state, "
                + ":challenge, 'http://127.0.0.1:8765/mcp', 'mcp:tools', :now, :expires, :expires)")
                .param("id", CODE_ID.incrementAndGet())
                .param("handoff", sha256(handoff))
                .param("client", clientId)
                .param("owner", OWNER)
                .param("redirect", redirectUri)
                .param("state", state)
                .param("challenge", "c".repeat(43))
                .param("now", now())
                .param("expires", now().plusMinutes(2))
                .update();
        return handoff;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
