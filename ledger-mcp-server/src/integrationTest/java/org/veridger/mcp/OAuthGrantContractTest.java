// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.mcp.support.OAuthWire.JSON;
import static org.veridger.mcp.support.OAuthWire.noStore;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.McpOAuthContractTest;
import org.veridger.mcp.support.MutableTestClock;
import org.veridger.mcp.support.OAuthRows;
import org.veridger.mcp.support.OAuthWire;
import org.veridger.mcp.support.OAuthWire.Answer;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * How a grant behaves over HTTP: rotation, client authentication, reuse, replay, revocation and requests that arrive at
 * the same time. Each test looks at the stored family too, because a refusal that revokes must have committed the
 * revocation although the request was answered with an error.
 */
@VeridgerKind("INT")
@McpOAuthContractTest
class OAuthGrantContractTest {

    private static final String GRANT_REFUSED = "invalid_grant";

    @LocalServerPort
    private int port;

    private final JsonMapper json;
    private final OAuthRows rows;

    OAuthGrantContractTest(JsonMapper json, TestSql jdbc, MutableTestClock clock) {
        this.json = json;
        this.rows = new OAuthRows(jdbc, clock);
    }

    /** A client of one authentication method and how it says who it is. */
    private record Client(String id, String method) {

        Map<String, String> form(String... pairs) {
            Map<String, String> form = new LinkedHashMap<>();
            if (!"CLIENT_SECRET_BASIC".equals(method)) {
                form.put("client_id", id);
            }
            if ("CLIENT_SECRET_POST".equals(method)) {
                form.put("client_secret", OAuthRows.SECRET);
            }
            for (int i = 0; i < pairs.length; i += 2) {
                form.put(pairs[i], pairs[i + 1]);
            }
            return form;
        }

        String[] headers() {
            return "CLIENT_SECRET_BASIC".equals(method)
                    ? new String[] {"Authorization", OAuthWire.basic(id, OAuthRows.SECRET)} : new String[0];
        }
    }

    private OAuthWire wire() {
        return new OAuthWire(port, json);
    }

    private Client client(String method) {
        return new Client(rows.client(method), method);
    }

    private Answer token(Client client, String... pairs) {
        return wire().post("/oauth/token", client.form(pairs), client.headers());
    }

    private static String[] codeGrant(String code, String... more) {
        return Stream.concat(Stream.of("grant_type", "authorization_code", "code", code, "redirect_uri",
                OAuthRows.REDIRECT, "code_verifier", OAuthRows.VERIFIER), Stream.of(more)).toArray(String[]::new);
    }

    private Answer refresh(Client client, String refreshToken) {
        return token(client, "grant_type", "refresh_token", "refresh_token", refreshToken);
    }

    private Answer revoke(Client client, String token) {
        return wire().post("/oauth/revoke", client.form("token", token), client.headers());
    }

    private JsonNode issued(Answer answer) {
        assertThat(answer.status()).as(answer.body()).isEqualTo(200);
        return wire().tree(answer);
    }

    private JsonNode issuedByCode(Client client) {
        return issued(token(client, codeGrant(rows.code(client.id()))));
    }

    private static String refreshToken(JsonNode tokens) {
        return tokens.get("refresh_token").stringValue();
    }

    private static int mcp(RawHttp http, JsonNode tokens) {
        return http.initialize(Header.bearer(tokens.get("access_token").stringValue())).status();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWG14")
    @ParameterizedTest
    @ValueSource(strings = {"NONE", "CLIENT_SECRET_BASIC", "CLIENT_SECRET_POST"})
    @DisplayName("A client of each authentication method exchanges, refreshes twice and revokes; its stored "
            + "secret stays")
    void everyMethodRefreshesAndRevokes(String method) {
        Client client = client(method);
        String stored = rows.secretHash(client.id());

        JsonNode first = issuedByCode(client);
        JsonNode second = issued(refresh(client, refreshToken(first)));
        JsonNode third = issued(refresh(client, refreshToken(second)));
        wire().expect(revoke(client, refreshToken(third)), 200, noStore(), null);

        assertThat(rows.familyState(client.id())).isEqualTo("TOKEN_REVOKED");
        wire().expectError(refresh(client, refreshToken(third)), 400, GRANT_REFUSED);
        assertThat(rows.secretHash(client.id())).isEqualTo(stored);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWG15")
    @Test
    @DisplayName("A refresh token used again is invalid_grant and ends the family and every token of it")
    void reusedRefreshTokenEndsTheFamily(RawHttp http) {
        Client client = client("NONE");
        JsonNode first = issuedByCode(client);
        JsonNode second = issued(refresh(client, refreshToken(first)));
        assertThat(mcp(http, second)).isEqualTo(200);

        wire().expectError(refresh(client, refreshToken(first)), 400, GRANT_REFUSED);

        assertThat(rows.familyState(client.id())).isEqualTo("REUSE_DETECTED");
        wire().expectError(refresh(client, refreshToken(second)), 400, GRANT_REFUSED);
        assertThat(mcp(http, second)).isEqualTo(401);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWG16")
    @ParameterizedTest
    @ValueSource(strings = {OAuthRows.REDIRECT, "http://127.0.0.1:1/cb"})
    @DisplayName("A code used again by its client with the verifier ends the family, whatever redirect URI it names")
    void replayedCodeEndsTheFamily(String redirectUri, RawHttp http) {
        Client client = client("NONE");
        String code = rows.code(client.id());
        JsonNode tokens = issued(token(client, codeGrant(code)));

        wire().expectError(token(client, codeGrant(code, "redirect_uri", redirectUri)), 400, GRANT_REFUSED);

        assertThat(rows.familyState(client.id())).isEqualTo("CODE_REPLAY");
        wire().expectError(refresh(client, refreshToken(tokens)), 400, GRANT_REFUSED);
        assertThat(mcp(http, tokens)).isEqualTo(401);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWG17")
    @Test
    @DisplayName("Another client's code, refresh token or revocation changes nothing of the grant")
    void anotherClientChangesNothing(RawHttp http) {
        Client owner = client("NONE");
        Client other = client("CLIENT_SECRET_POST");
        String code = rows.code(owner.id());

        wire().expectError(token(other, codeGrant(code)), 400, GRANT_REFUSED);
        assertThat(rows.used(code)).isFalse();
        JsonNode tokens = issued(token(owner, codeGrant(code)));

        wire().expectError(refresh(other, refreshToken(tokens)), 400, GRANT_REFUSED);
        wire().expect(revoke(other, refreshToken(tokens)), 200, noStore(), null);
        wire().expect(revoke(other, tokens.get("access_token").stringValue()), 200, noStore(), null);

        assertThat(rows.familyState(owner.id())).isEqualTo("LIVE");
        assertThat(mcp(http, tokens)).isEqualTo(200);
        issued(refresh(owner, refreshToken(tokens)));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWG18")
    @ParameterizedTest
    @ValueSource(strings = {"the access token", "the refresh token already rotated"})
    @DisplayName("Revoking an access token or a rotated refresh token ends the whole family")
    void revokingAnyTokenEndsTheFamily(String which, RawHttp http) {
        Client client = client("NONE");
        JsonNode first = issuedByCode(client);
        JsonNode second = issued(refresh(client, refreshToken(first)));

        wire().expect(revoke(client, "the access token".equals(which)
                ? second.get("access_token").stringValue() : refreshToken(first)), 200, noStore(), null);

        assertThat(rows.familyState(client.id())).isEqualTo("TOKEN_REVOKED");
        wire().expectError(refresh(client, refreshToken(second)), 400, GRANT_REFUSED);
        assertThat(mcp(http, second)).isEqualTo(401);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWG19")
    @Test
    @DisplayName("A refresh that drops offline_access answers no refresh_token member and the old one is spent")
    void refreshWithoutOfflineAccess() {
        Client client = client("NONE");
        String refreshToken = refreshToken(issuedByCode(client));

        Answer answer = token(client, "grant_type", "refresh_token", "refresh_token", refreshToken, "scope",
                "mcp:tools");

        assertThat(answer.status()).as(answer.body()).isEqualTo(200);
        assertThat(answer.headers()).isEqualTo(noStore("content-type", JSON));
        assertThat(wire().tree(answer).propertyNames())
                .containsExactlyInAnyOrder("access_token", "token_type", "expires_in", "scope");
        assertThat(wire().tree(answer).get("scope").stringValue()).isEqualTo("mcp:tools");
        wire().expectError(refresh(client, refreshToken), 400, GRANT_REFUSED);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-NEWG20")
    @ParameterizedTest
    @ValueSource(strings = {"authorization_code", "refresh_token"})
    @DisplayName("Of two requests at once with one code or refresh token one gets tokens, and the family is then ended")
    void twoRequestsAtOnce(String grant) {
        Client client = client("NONE");
        Map<String, String> form = "refresh_token".equals(grant)
                ? client.form("grant_type", grant, "refresh_token", refreshToken(issuedByCode(client)))
                : client.form(codeGrant(rows.code(client.id())));
        OAuthWire wire = wire();

        List<Answer> answers = Stream.of(wire.postAsync("/oauth/token", new HashMap<>(form)),
                        wire.postAsync("/oauth/token", new HashMap<>(form)))
                .toList().stream().map(CompletableFuture::join).toList();

        assertThat(answers).extracting(Answer::status).containsExactlyInAnyOrder(200, 400);
        for (Answer answer : answers) {
            if (answer.status() == 400) {
                wire.expectError(answer, 400, GRANT_REFUSED);
            }
        }
        assertThat(rows.familyState(client.id()))
                .isEqualTo("refresh_token".equals(grant) ? "REUSE_DETECTED" : "CODE_REPLAY");
    }
}
