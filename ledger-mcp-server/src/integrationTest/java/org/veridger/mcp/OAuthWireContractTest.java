// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.veridger.mcp.support.OAuthWire.FORM;
import static org.veridger.mcp.support.OAuthWire.JSON;
import static org.veridger.mcp.support.OAuthWire.noStore;
import static org.veridger.mcp.support.OAuthWire.uncached;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.oauth.OAuthEndpointPolicy;
import org.veridger.mcp.support.McpOAuthContractTest;
import org.veridger.mcp.support.OAuthContractInfrastructure;
import org.veridger.mcp.support.OAuthRows;
import org.veridger.mcp.support.OAuthWire;
import org.veridger.mcp.support.OAuthWire.Answer;
import org.veridger.testplatform.database.StoredRows;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the OAuth endpoints of the MCP server answer on the wire: the documents, the answers of the token, revocation
 * and registration endpoints and every kind of refusal, with status, headers and body. Only HTTP is asked, so these
 * answers stay the measure when the code behind them changes.
 */
@VeridgerKind("INT")
@McpOAuthContractTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
class OAuthWireContractTest {

    private static final String ISSUER = "http://127.0.0.1:8765";
    private static final String BASIC_CHALLENGE = "Basic realm=\"veridger-oauth\"";
    private static final List<String> DOCUMENTS = List.of("/.well-known/oauth-protected-resource",
            "/.well-known/oauth-protected-resource/mcp", "/.well-known/oauth-authorization-server",
            "/.well-known/jwks.json");
    private static final String REGISTRATION = "{\"client_name\":\"Wire\",\"redirect_uris\":[\""
            + OAuthRows.REDIRECT + "\"]}";

    private static final String PROTECTED_RESOURCE = """
            {"resource":"http://127.0.0.1:8765/mcp","authorization_servers":["http://127.0.0.1:8765"],
             "bearer_methods_supported":["header"],"scopes_supported":["mcp:tools","offline_access"]}""";
    private static final String AUTHORIZATION_SERVER = """
            {"issuer":"http://127.0.0.1:8765",
             "authorization_endpoint":"http://127.0.0.1:8766/oauth/authorize",
             "token_endpoint":"http://127.0.0.1:8765/oauth/token",
             "revocation_endpoint":"http://127.0.0.1:8765/oauth/revoke",
             "jwks_uri":"http://127.0.0.1:8765/.well-known/jwks.json",
             "registration_endpoint":"http://127.0.0.1:8765/oauth/register",
             "scopes_supported":["mcp:tools","offline_access"],
             "response_types_supported":["code"],
             "grant_types_supported":["authorization_code","refresh_token"],
             "token_endpoint_auth_methods_supported":["none","client_secret_post","client_secret_basic"],
             "revocation_endpoint_auth_methods_supported":["none","client_secret_post","client_secret_basic"],
             "code_challenge_methods_supported":["S256"]}""";
    /** The public key of the key file of release 18.3.0, the only key of this server. */
    private static final String KEYS = """
            {"keys":[{"kty":"OKP","crv":"Ed25519","use":"sig","alg":"EdDSA",
             "kid":"d9e00c22e1621c6f83c5dad72473a7a4","x":"FVwgWPEwsLRTvBF4B2FtKGHGNdi5RbOMUwuSq0NRH04"}]}""";

    @LocalServerPort
    private int port;

    private final JsonMapper json;
    private final TestSql jdbc;
    private final Clock clock;
    private final OAuthRows rows;
    private final OAuthEndpointPolicy policy;

    OAuthWireContractTest(JsonMapper json, TestSql jdbc, Clock clock, OAuthEndpointPolicy policy) {
        this.json = json;
        this.jdbc = jdbc;
        this.clock = clock;
        this.rows = new OAuthRows(jdbc, clock);
        this.policy = policy;
    }

    private OAuthWire wire() {
        return new OAuthWire(port, json);
    }

    private static Stream<Arguments> documents() {
        return Stream.of(arguments(DOCUMENTS.get(0), PROTECTED_RESOURCE),
                arguments(DOCUMENTS.get(1), PROTECTED_RESOURCE),
                arguments(DOCUMENTS.get(2), AUTHORIZATION_SERVER), arguments(DOCUMENTS.get(3), KEYS));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10699")
    @ParameterizedTest(name = "{0}")
    @MethodSource("documents")
    @DisplayName("Each discovery document and the key set have exactly these members and headers")
    void discoveryDocuments(String path, String document) {
        OAuthWire wire = wire();

        wire.expect(wire.get(path), 200, uncached("content-type", JSON), document);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10700")
    @ParameterizedTest
    @ValueSource(strings = {"authorization_code", "refresh_token"})
    @DisplayName("A token answer has these headers and members, and the access token these header and claim members")
    void tokenAnswer(String grant) {
        OAuthWire wire = wire();
        String clientId = rows.client("NONE");
        Answer answer = wire.post("/oauth/token", exchange(clientId, rows.code(clientId)));
        if ("refresh_token".equals(grant)) {
            answer = wire.post("/oauth/token", Map.of("grant_type", grant, "client_id", clientId,
                    "refresh_token", wire.tree(answer).get("refresh_token").stringValue()));
        }

        assertThat(answer.status()).as(answer.body()).isEqualTo(200);
        assertThat(answer.headers()).isEqualTo(noStore("content-type", JSON));
        JsonNode body = wire.tree(answer);
        assertThat(body.propertyNames())
                .containsExactlyInAnyOrder("access_token", "token_type", "expires_in", "refresh_token", "scope");
        assertThat(body.get("token_type").stringValue()).isEqualTo("Bearer");
        assertThat(body.get("expires_in").longValue()).isEqualTo(900);
        assertThat(body.get("scope").stringValue()).isEqualTo(OAuthRows.FULL_SCOPE);
        assertThat(body.get("refresh_token").stringValue()).matches("[A-Za-z0-9_-]{43}");

        String[] parts = body.get("access_token").stringValue().split("\\.");
        assertThat(parts).hasSize(3);
        assertThat(part(parts[0])).isEqualTo(json.readTree("{\"alg\":\"EdDSA\",\"typ\":\"at+jwt\",\"kid\":\""
                + OAuthContractInfrastructure.KEY_ID + "\"}"));
        JsonNode claims = part(parts[1]);
        assertThat(claims.propertyNames())
                .containsExactlyInAnyOrder("iss", "aud", "sub", "cid", "fam", "scope", "iat", "exp", "jti");
        assertThat(claims.get("iss").stringValue()).isEqualTo(ISSUER);
        assertThat(claims.get("aud").stringValue()).isEqualTo(OAuthRows.RESOURCE);
        assertThat(claims.get("sub").stringValue()).isEqualTo("oauth:contract");
        assertThat(claims.get("cid").stringValue()).isEqualTo(clientId);
        assertThat(claims.get("scope").stringValue()).isEqualTo(OAuthRows.FULL_SCOPE);
        assertThat(claims.get("iat").longValue()).isEqualTo(clock.instant().getEpochSecond());
        assertThat(claims.get("exp").longValue()).isEqualTo(clock.instant().getEpochSecond() + 900);
    }

    private static Stream<Arguments> registrations() {
        String uris = "\"redirect_uris\":[\"" + OAuthRows.REDIRECT + "\"]";
        return Stream.of(
                arguments("name and URI only", "{" + uris + "}", "Dynamic MCP Client", "none"),
                arguments("unknown members and empty lists", "{\"client_name\":\"Wire\"," + uris
                        + ",\"grant_types\":[],\"response_types\":[],\"scope\":\"x\",\"jwks_uri\":\"zz\"}",
                        "Wire", "none"),
                arguments("secret in Basic", "{\"client_name\":\"Wire\"," + uris
                        + ",\"token_endpoint_auth_method\":\"client_secret_basic\"}", "Wire", "client_secret_basic"),
                arguments("secret in the form", "{\"client_name\":\"Wire\"," + uris
                        + ",\"token_endpoint_auth_method\":\"client_secret_post\"}", "Wire", "client_secret_post"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10701")
    @ParameterizedTest(name = "{0}")
    @MethodSource("registrations")
    @DisplayName("A registration answer has these headers and members, with a secret only for a confidential client")
    void registrationAnswer(String name, String request, String clientName, String method) {
        OAuthWire wire = wire();

        Answer answer = wire.send("POST", "/oauth/register", JSON, request);

        assertThat(answer.status()).as(answer.body()).isEqualTo(201);
        assertThat(answer.headers()).isEqualTo(noStore("content-type", JSON));
        Map<String, Object> body = new LinkedHashMap<>();
        wire.tree(answer).properties().forEach(member -> body.put(member.getKey(), member.getValue()));
        forget(wire, answer);
        assertThat(((JsonNode) body.remove("client_id")).stringValue()).matches("oc_[A-Za-z0-9_-]{24}");
        if (!"none".equals(method)) {
            assertThat(((JsonNode) body.remove("client_secret")).stringValue()).matches("ocs_[A-Za-z0-9_-]{43}");
            assertThat(((JsonNode) body.remove("client_secret_expires_at")).longValue()).isZero();
        }
        assertThat(json.readTree(json.writeValueAsString(body))).isEqualTo(json.readTree("{\"client_id_issued_at\":"
                + clock.instant().getEpochSecond() + ",\"client_name\":\"" + clientName + "\",\"redirect_uris\":[\""
                + OAuthRows.REDIRECT + "\"],\"grant_types\":[\"authorization_code\",\"refresh_token\"],"
                + "\"response_types\":[\"code\"],\"token_endpoint_auth_method\":\"" + method + "\"}"));
    }

    /** A token request that is refused: what it changes of a good code exchange, and how it is answered. */
    private record Refusal(Function<Map<String, String>, Map<String, String>> change, String authorization, int status,
            String error, boolean challenge) {
    }

    private static Function<Map<String, String>, Map<String, String>> set(String... pairs) {
        return form -> {
            for (int i = 0; i < pairs.length; i += 2) {
                form.put(pairs[i], pairs[i + 1]);
            }
            return form;
        };
    }

    private static Function<Map<String, String>, Map<String, String>> without(String... names) {
        return form -> {
            List.of(names).forEach(form.keySet()::remove);
            return form;
        };
    }

    private static Arguments refused(String name, String clientMethod,
            Function<Map<String, String>, Map<String, String>> change, int status, String error) {
        return arguments(name, clientMethod, new Refusal(change, "", status, error, false));
    }

    private static Arguments basic(String name, String clientMethod, String authorization,
            Function<Map<String, String>, Map<String, String>> change, int status, String error, boolean challenge) {
        return arguments(name, clientMethod, new Refusal(change, authorization, status, error, challenge));
    }

    private static Stream<Arguments> tokenRefusals() {
        Function<Map<String, String>, Map<String, String>> noClient = without("client_id");
        Function<Map<String, String>, Map<String, String>> asIs = form -> form;
        return Stream.of(
                refused("no grant_type", "NONE", without("grant_type"), 400, "invalid_request"),
                refused("password grant", "NONE", set("grant_type", "password"), 400, "unsupported_grant_type"),
                refused("client_credentials grant", "NONE", set("grant_type", "client_credentials"), 400,
                        "unsupported_grant_type"),
                refused("no client at all", "NONE", noClient, 401, "invalid_client"),
                refused("unknown client", "NONE", set("client_id", "oc_nobody"), 401, "invalid_client"),
                refused("a public client with a secret", "NONE", set("client_secret", "x"), 401, "invalid_client"),
                refused("a confidential client without one", "CLIENT_SECRET_POST", asIs, 401, "invalid_client"),
                refused("a wrong secret in the form", "CLIENT_SECRET_POST", set("client_secret", "wrong"), 401,
                        "invalid_client"),
                refused("the secret in the form of a Basic client", "CLIENT_SECRET_BASIC",
                        set("client_secret", OAuthRows.SECRET), 401, "invalid_client"),
                basic("a wrong secret in Basic", "CLIENT_SECRET_BASIC", "wrong", noClient, 401, "invalid_client", true),
                basic("a wrong secret in lower-case basic", "CLIENT_SECRET_BASIC", "lower", noClient, 401,
                        "invalid_client", true),
                basic("Basic that is no Base64", "CLIENT_SECRET_BASIC", "garbage", noClient, 401, "invalid_client",
                        true),
                basic("Basic for a public client", "NONE", "good", noClient, 401, "invalid_client", true),
                basic("Basic for a client of the form", "CLIENT_SECRET_POST", "good", noClient, 401, "invalid_client",
                        true),
                // RFC 6749 section 5.2: a client that tried the Authorization header is answered with a challenge
                basic("a Bearer token as client authentication", "NONE", "bearer", asIs, 401, "invalid_client", true),
                basic("Basic and a secret in the form", "CLIENT_SECRET_BASIC", "good",
                        set("client_secret", OAuthRows.SECRET), 400, "invalid_request", false),
                basic("Basic and another client_id in the form", "CLIENT_SECRET_BASIC", "good",
                        set("client_id", "oc_other"), 400, "invalid_request", false),
                refused("no code", "NONE", without("code"), 400, "invalid_request"),
                refused("no code_verifier", "NONE", without("code_verifier"), 400, "invalid_request"),
                refused("a code_verifier too short", "NONE", set("code_verifier", "short"), 400, "invalid_request"),
                refused("no redirect_uri", "NONE", without("redirect_uri"), 400, "invalid_request"),
                refused("unknown code", "NONE", set("code", "no-such-code"), 400, "invalid_grant"),
                refused("another code_verifier", "NONE", set("code_verifier", "x".repeat(43)), 400, "invalid_grant"),
                refused("another redirect_uri", "NONE", set("redirect_uri", "http://127.0.0.1:1/cb"), 400,
                        "invalid_grant"),
                refused("another resource", "NONE", set("resource", "http://127.0.0.1:1/mcp"), 400, "invalid_target"),
                refused("a scope that was not granted", "NONE", set("scope", "mcp:tools admin"), 400, "invalid_scope"),
                refused("no refresh_token", "NONE", set("grant_type", "refresh_token"), 400, "invalid_request"),
                refused("unknown refresh_token", "NONE",
                        set("grant_type", "refresh_token", "refresh_token", "nothing"), 400, "invalid_grant"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10725")
    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:54390/café", "http://127.0.0.1:54390/콜백",
            "http://127.0.0.1:54390/cb?from=한글", "http://127.0.0.1:54390/%ED%95%9C/글"})
    @DisplayName("A redirect URI outside ASCII or with percent-encoded parts is registered and answered as it was sent")
    void registrationKeepsTheRedirectUri(String redirectUri) {
        OAuthWire wire = wire();

        Answer answer = wire.send("POST", "/oauth/register", JSON, "{\"redirect_uris\":[\"" + redirectUri + "\"]}");

        assertThat(answer.status()).as(answer.body()).isEqualTo(201);
        forget(wire, answer);
        assertThat(wire.tree(answer).get("redirect_uris").get(0).stringValue()).isEqualTo(redirectUri);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10702")
    @ParameterizedTest(name = "{0}")
    @MethodSource("tokenRefusals")
    @DisplayName("A refused token request is answered with its status and error, challenges an Authorization "
            + "header that failed, and uses nothing")
    void tokenRefusal(String name, String clientMethod, Refusal refusal) {
        OAuthWire wire = wire();
        String clientId = rows.client(clientMethod);
        String code = rows.code(clientId);
        Map<String, String> form = refusal.change().apply(exchange(clientId, code));
        String[] authorization = switch (refusal.authorization()) {
            case "good" -> new String[] {"Authorization", OAuthWire.basic(clientId, OAuthRows.SECRET)};
            case "wrong" -> new String[] {"Authorization", OAuthWire.basic(clientId, "wrong")};
            case "lower" -> new String[] {"Authorization", OAuthWire.basic(clientId, "wrong")
                    .replace("Basic", "basic")};
            case "garbage" -> new String[] {"Authorization", "Basic !!!"};
            case "bearer" -> new String[] {"Authorization", "Bearer x"};
            default -> new String[0];
        };

        Answer answer = wire.post("/oauth/token", form, authorization);

        wire.expect(answer, refusal.status(), refusal.challenge()
                ? noStore("content-type", JSON, "www-authenticate", BASIC_CHALLENGE)
                : noStore("content-type", JSON), "{\"error\":\"" + refusal.error() + "\"}");
        assertThat(rows.used(code)).as("the code is used").isFalse();
        assertThat(rows.families(clientId)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10703")
    @Test
    @DisplayName("A code past its lifetime and a request whose body is empty are refused")
    void expiredCodeAndEmptyBody() {
        OAuthWire wire = wire();
        String clientId = rows.client("NONE");

        wire.expectError(wire.post("/oauth/token", exchange(clientId, rows.code(clientId, 0))), 400, "invalid_grant");
        wire.expectError(wire.send("POST", "/oauth/token", FORM, null), 400, "invalid_request");
        wire.expectError(wire.send("POST", "/oauth/revoke", FORM, null), 400, "invalid_request");
        assertThat(rows.families(clientId)).isZero();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10704")
    @Test
    @DisplayName("A revocation is answered 200 with no body also for an unknown token and hint, and refused "
            + "without its parts")
    void revocationAnswers() {
        OAuthWire wire = wire();
        String clientId = rows.client("NONE");
        String confidential = rows.client("CLIENT_SECRET_BASIC");

        wire.expect(wire.post("/oauth/revoke", Map.of("client_id", clientId, "token", "unknown",
                "token_type_hint", "no-such-hint")), 200, noStore(), null);
        wire.expectError(wire.post("/oauth/revoke", Map.of("client_id", clientId)), 400, "invalid_request");
        wire.expectError(wire.post("/oauth/revoke", Map.of("token", "unknown")), 401, "invalid_client");
        wire.expect(wire.post("/oauth/revoke", Map.of("token", "unknown"), "Authorization",
                OAuthWire.basic(confidential, "wrong")), 401,
                noStore("content-type", JSON, "www-authenticate", BASIC_CHALLENGE), "{\"error\":\"invalid_client\"}");
        wire.expect(wire.post("/oauth/revoke", Map.of("token", "unknown"), "Authorization",
                OAuthWire.basic(confidential, OAuthRows.SECRET)), 200, noStore(), null);
        // RFC 6749 section 5.2, which RFC 7009 section 2.2.1 takes over
        wire.expect(wire.post("/oauth/revoke", Map.of("client_id", clientId, "token", "unknown"),
                "Authorization", "Bearer x"), 401,
                noStore("content-type", JSON, "www-authenticate", BASIC_CHALLENGE), "{\"error\":\"invalid_client\"}");
        wire.expectError(wire.send("POST", "/oauth/revoke", FORM, "token=a&token=b&client_id=" + clientId), 400,
                "invalid_request");
    }

    private static Stream<Arguments> registrationRefusals() {
        String start = "{\"client_name\":\"Wire\",\"redirect_uris\":[\"" + OAuthRows.REDIRECT + "\"],";
        return Stream.of(
                arguments("no body", null, "invalid_client_metadata"),
                arguments("the JSON null", "null", "invalid_client_metadata"),
                arguments("no member", "{}", "invalid_redirect_uri"),
                arguments("no redirect URI", "{\"client_name\":\"Wire\",\"redirect_uris\":[]}", "invalid_redirect_uri"),
                arguments("http to another host",
                        "{\"client_name\":\"Wire\",\"redirect_uris\":[\"http://other.example/cb\"]}",
                        "invalid_redirect_uri"),
                arguments("the scheme of an app", "{\"redirect_uris\":[\"com.example.app:/callback\"]}",
                        "invalid_redirect_uri"),
                arguments("a host outside ASCII", "{\"redirect_uris\":[\"https://한글.example/cb\"]}",
                        "invalid_redirect_uri"),
                arguments("an unknown authentication method", start
                        + "\"token_endpoint_auth_method\":\"private_key_jwt\"}", "invalid_client_metadata"),
                arguments("another grant type", start + "\"grant_types\":[\"client_credentials\"]}",
                        "invalid_client_metadata"),
                arguments("another response type", start + "\"response_types\":[\"token\"]}",
                        "invalid_client_metadata"));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10705")
    @ParameterizedTest(name = "{0}")
    @MethodSource("registrationRefusals")
    @DisplayName("A refused registration is answered 400 with its error and registers no client")
    void registrationRefusal(String name, String request, String error) {
        OAuthWire wire = wire();
        long before = clients();

        wire.expectError(wire.send("POST", "/oauth/register", JSON, request), 400, error);

        assertThat(clients()).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10706")
    @Test
    @DisplayName("Unreadable JSON is invalid_client_metadata, another content type a problem document, another method 403")
    void requestsNoHandlerTakes() {
        OAuthWire wire = wire();

        // RFC 7591 section 3.2.2: a registration that cannot be processed is answered with its error document
        for (String broken : List.of("{", "[]")) {
            wire.expectError(wire.send("POST", "/oauth/register", JSON, broken), 400, "invalid_client_metadata");
        }
        for (String path : List.of("/oauth/token", "/oauth/revoke")) {
            unsupported(wire, path, JSON, "'application/json'", FORM);
            unsupported(wire, path, null, "'null'", FORM);
        }
        unsupported(wire, "/oauth/register", FORM, "'application/x-www-form-urlencoded'", JSON);
        for (String path : List.of("/oauth/token", "/oauth/revoke", "/oauth/register")) {
            wire.expectForbidden(wire.get(path), path);
        }
        wire.expectForbidden(wire.send("PUT", "/oauth/token", FORM, "a=b"), "/oauth/token");
        wire.expectForbidden(wire.send("POST", DOCUMENTS.get(3), FORM, "a=b"), DOCUMENTS.get(3));
    }

    private static void unsupported(OAuthWire wire, String path, @Nullable String contentType, String named,
            String accepted) {
        wire.expect(wire.send("POST", path, contentType, "a=b"), 415,
                uncached("content-type", "application/problem+json", "accept", accepted),
                "{\"detail\":\"Content-Type " + named + " is not supported.\",\"instance\":\"" + path
                        + "\",\"status\":415,\"title\":\"Unsupported Media Type\"}");
    }

    private static Stream<Arguments> oversizedBodies() {
        // the two other cases (a declared length to /oauth/register, chunks to /oauth/token) are in OAuthServerFlowTest
        return Stream.of(arguments("/oauth/token", FORM, false), arguments("/oauth/revoke", FORM, false),
                arguments("/oauth/revoke", FORM, true), arguments("/oauth/register", JSON, true));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10707")
    @ParameterizedTest(name = "{0} chunked={2}")
    @MethodSource("oversizedBodies")
    @DisplayName("A body above the limit is 413 PAYLOAD_TOO_LARGE at each endpoint, with a declared length "
            + "and in chunks")
    void oversizedBody(String path, String contentType, boolean chunked) {
        OAuthWire wire = wire();
        String body = "token=" + "x".repeat(5000);

        Answer answer = chunked ? wire.sendChunked(path, contentType, body)
                : wire.send("POST", path, contentType, body);

        wire.expect(answer, 413, uncached("content-type", "application/problem+json"),
                "{\"detail\":\"The request body is too large.\",\"instance\":\"" + path + "\",\"status\":413,"
                        + "\"title\":\"Content Too Large\",\"code\":\"PAYLOAD_TOO_LARGE\"}");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10708")
    @Test
    @DisplayName("With no allowed origin every request with an Origin header, also this server's own, is 403 "
            + "without CORS")
    void everyOriginIsRefusedWhenNoneIsAllowed() {
        OAuthWire wire = wire();
        String clientId = rows.client("NONE");
        String code = rows.code(clientId);
        long before = clients();

        for (String origin : List.of("http://other.example", "http://127.0.0.1:" + port, "null")) {
            for (String path : DOCUMENTS) {
                wire.expectForbidden(wire.get(path, "Origin", origin), path);
            }
            wire.expectForbidden(wire.post("/oauth/token", exchange(clientId, code), "Origin", origin), "/oauth/token");
            wire.expectForbidden(wire.post("/oauth/revoke", Map.of("client_id", clientId, "token", "x"), "Origin",
                    origin), "/oauth/revoke");
            wire.expectForbidden(wire.send("POST", "/oauth/register", JSON, REGISTRATION, "Origin", origin),
                    "/oauth/register");
        }
        // a preflight is answered, and grants nothing
        wire.expect(wire.send("OPTIONS", "/oauth/token", null, null, "Origin", "http://other.example",
                "Access-Control-Request-Method", "POST"), 200, uncached(), null);
        assertThat(rows.used(code)).isFalse();
        assertThat(clients()).isEqualTo(before);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10709")
    @Test
    @DisplayName("A Bearer header changes nothing about the discovery documents, the key set and a registration")
    void discoveryAndRegistrationIgnoreABearerToken() {
        OAuthWire wire = wire();

        for (String path : DOCUMENTS) {
            assertThat(wire.get(path, "Authorization", "Bearer x")).isEqualTo(wire.get(path));
        }
        Answer registered = wire.send("POST", "/oauth/register", JSON, REGISTRATION, "Authorization", "Bearer x");
        assertThat(registered.status()).as(registered.body()).isEqualTo(201);
        forget(wire, registered);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10710")
    @ParameterizedTest
    @ValueSource(strings = {"/oauth2/token", "/oauth2/revoke", "/oauth2/introspect", "/oauth2/authorize",
            "/oauth2/jwks", "/oauth/introspect", "/oauth/authorize", "/connect/register", "/userinfo",
            "/.well-known/openid-configuration"})
    @DisplayName("A path that other authorization servers serve is not open: the bearer challenge of /mcp, "
            + "nothing else")
    void otherPathsAreNotOpen(String path) {
        OAuthWire wire = wire();
        var challenge = uncached("www-authenticate",
                "Bearer resource_metadata=\"" + ISSUER + "/.well-known/oauth-protected-resource\"");

        wire.expect(wire.get(path), 401, challenge, null);
        wire.expect(wire.post(path, Map.of("token", "x")), 401, challenge, null);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10711")
    @Test
    @DisplayName("PAUSED serves discovery and revocation and refuses new codes and clients with 503 before "
            + "reading who asks; OFF answers 404 with no body")
    void operationalStates() {
        OAuthWire wire = wire();
        String clientId = rows.client("NONE");
        String code = rows.code(clientId, 600);
        Map<String, String> unknownClient = exchange("oc_nobody", code);
        try {
            state("PAUSED");
            wire.expect(wire.get(DOCUMENTS.get(0)), 200, uncached("content-type", JSON), PROTECTED_RESOURCE);
            wire.expect(wire.get(DOCUMENTS.get(1)), 200, uncached("content-type", JSON), PROTECTED_RESOURCE);
            wire.expect(wire.get(DOCUMENTS.get(2)), 200, uncached("content-type", JSON), AUTHORIZATION_SERVER);
            wire.expect(wire.get(DOCUMENTS.get(3)), 200, uncached("content-type", JSON), KEYS);
            wire.expect(wire.post("/oauth/revoke", Map.of("client_id", clientId, "token", "x")), 200, noStore(), null);
            wire.expectError(wire.post("/oauth/token", exchange(clientId, code)), 503, "temporarily_unavailable");
            wire.expectError(wire.post("/oauth/token", unknownClient), 503, "temporarily_unavailable");
            wire.expectError(wire.send("POST", "/oauth/register", JSON, "{}"), 503, "temporarily_unavailable");

            state("OFF");
            for (String path : DOCUMENTS) {
                wire.expect(wire.get(path), 404, uncached(), null);
            }
            wire.expect(wire.post("/oauth/token", exchange(clientId, code)), 404, uncached(), null);
            wire.expect(wire.send("POST", "/oauth/token", FORM, "a=1&a=2"), 404, uncached(), null);
            wire.expect(wire.post("/oauth/revoke", Map.of("client_id", clientId, "token", "x")), 404, uncached(), null);
            wire.expect(wire.send("POST", "/oauth/register", JSON, REGISTRATION), 404, uncached(), null);
            // the query is refused before the state is looked at
            wire.expectError(wire.send("POST", "/oauth/token?a=b", FORM, "a=b"), 400, "invalid_request");
        } finally {
            state("ON");
        }
        assertThat(rows.used(code)).isFalse();
    }

    /** Removes the client that the answer registered; the answer is what it was. */
    private void forget(OAuthWire wire, Answer registered) {
        OAuthRows.forget(jdbc, wire.tree(registered).get("client_id").stringValue());
    }

    /** Sets the state as the owner's console does, and drops what the server keeps of the old one. */
    private void state(String state) {
        jdbc.sql("UPDATE oauth_setting SET op_state = :state").param("state", state).update();
        policy.invalidateCache();
    }

    private long clients() {
        return jdbc.sql("SELECT COUNT(*) FROM oauth_client").query(Long.class).single();
    }

    private JsonNode part(String encoded) {
        return json.readTree(new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8));
    }

    private static Map<String, String> exchange(String clientId, String code) {
        return new LinkedHashMap<>(Map.of("grant_type", "authorization_code", "client_id", clientId, "code", code,
                "redirect_uri", OAuthRows.REDIRECT, "code_verifier", OAuthRows.VERIFIER));
    }
}
