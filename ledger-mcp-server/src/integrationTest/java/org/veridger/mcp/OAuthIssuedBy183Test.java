// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.mcp.support.OAuthWire.noStore;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.McpOAuthContractTest;
import org.veridger.mcp.support.OAuthContractInfrastructure;
import org.veridger.mcp.support.OAuthRows;
import org.veridger.mcp.support.OAuthWire;
import org.veridger.mcp.support.OAuthWire.Answer;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.RawHttp.Reply;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * An upgrade keeps the clients connected: the access token, the refresh tokens, the client secret and the unused code
 * that release 18.3.0 gave out work on this server with the rows and the key file that release left. Every test starts
 * from those rows as the release left them.
 */
@VeridgerKind("INT")
@McpOAuthContractTest
class OAuthIssuedBy183Test {

    private static final String REDIRECT = "http://127.0.0.1:51300/oauth/callback";

    @LocalServerPort
    private int port;

    private final JsonMapper json;
    private final TestSql jdbc;
    private final OAuthRows rows;
    private final Properties issued = OAuthContractInfrastructure.issued();

    OAuthIssuedBy183Test(JsonMapper json, TestSql jdbc, Clock clock) {
        this.json = json;
        this.jdbc = jdbc;
        this.rows = new OAuthRows(jdbc, clock);
    }

    // every test spends what it reads: a token rotates, a connection is revoked, a code is used
    @BeforeEach
    void asTheEarlierReleaseLeftThem() {
        OAuthContractInfrastructure.putClientsBack(jdbc);
    }

    private OAuthWire wire() {
        return new OAuthWire(port, json);
    }

    private String issued(String name) {
        String value = issued.getProperty(name);
        assertThat(value).as(name).isNotBlank();
        return value;
    }

    private JsonNode tokens(Answer answer) {
        assertThat(answer.status()).as(answer.body()).isEqualTo(200);
        return wire().tree(answer);
    }

    private Map<String, String> confidentialRefresh(String token) {
        return Map.of("grant_type", "refresh_token", "client_id", issued("confidential.client-id"),
                "client_secret", issued("confidential.client-secret"), "refresh_token", issued(token));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10719")
    @Test
    @DisplayName("An access token of 18.3.0 opens /mcp as its author, its refresh token rotates into a token "
            + "of the same shape, and a revocation ends both")
    void connectionOfTheEarlierReleaseCarriesOn(RawHttp http) {
        String clientId = issued("public.client-id");
        Header bearer = Header.bearer(issued("live.access-token"));

        String session = http.openSession(bearer);
        try {
            Reply whoami = http.callTool(session, "ledger_whoami", Map.of(), bearer);
            assertThat(whoami.status()).isEqualTo(200);
            assertThat(whoami.payload()).contains("oauth:fixture-live");
        } finally {
            http.delete("/mcp", bearer, Header.session(session));
        }

        JsonNode next = tokens(wire().post("/oauth/token", Map.of("grant_type", "refresh_token", "client_id", clientId,
                "refresh_token", issued("live.refresh-token"))));
        String[] before = issued("live.access-token").split("\\.");
        String[] after = next.get("access_token").stringValue().split("\\.");
        assertThat(part(after[0])).isEqualTo(part(before[0]));
        assertThat(part(after[1]).propertyNames())
                .containsExactlyInAnyOrderElementsOf(part(before[1]).propertyNames());
        for (String claim : new String[] {"iss", "aud", "sub", "cid", "fam", "scope"}) {
            assertThat(part(after[1]).get(claim)).as(claim).isEqualTo(part(before[1]).get(claim));
        }

        wire().expect(wire().post("/oauth/revoke", Map.of("client_id", clientId, "token",
                next.get("refresh_token").stringValue())), 200, noStore(), null);
        wire().expectError(wire().post("/oauth/token", Map.of("grant_type", "refresh_token", "client_id", clientId,
                "refresh_token", next.get("refresh_token").stringValue())), 400, "invalid_grant");
        assertThat(http.initialize(bearer).status()).isEqualTo(401);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10720")
    @Test
    @DisplayName("A client secret of 18.3.0 refreshes, and a refresh token that 18.3.0 had rotated still ends "
            + "its family")
    void secretAndRotatedTokenOfTheEarlierRelease() {
        String clientId = issued("confidential.client-id");

        JsonNode next = tokens(wire().post("/oauth/token", confidentialRefresh("rotated.new-refresh-token")));
        assertThat(next.get("refresh_token").stringValue()).isNotBlank();

        wire().expectError(wire().post("/oauth/token", confidentialRefresh("rotated.old-refresh-token")), 400,
                "invalid_grant");
        assertThat(rows.familyState(clientId)).isEqualTo("REUSE_DETECTED");
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10721")
    @Test
    @DisplayName("An authorization code that 18.3.0 issued and nobody had used is exchanged after the upgrade")
    void unusedCodeOfTheEarlierRelease() {
        JsonNode tokens = tokens(wire().post("/oauth/token", Map.of("grant_type", "authorization_code",
                "client_id", issued("public.client-id"), "code", issued("pending.code"), "redirect_uri", REDIRECT,
                "code_verifier", issued("code-verifier"))));

        assertThat(tokens.get("scope").stringValue()).isEqualTo(OAuthRows.FULL_SCOPE);
    }

    private JsonNode part(String encoded) {
        return json.readTree(new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8));
    }
}
