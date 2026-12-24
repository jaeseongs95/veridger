// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.Args;
import org.veridger.mcp.support.Calls;
import org.veridger.mcp.support.McpServerTest;
import org.veridger.mcp.support.McpTestSettings;
import org.veridger.mcp.support.RawHttp;
import org.veridger.mcp.support.RawHttp.Header;
import org.veridger.mcp.support.Scenario;

/**
 * OCV-08: a default installation, where {@code ledger.mcp.oauth.enabled} is not set, writes nothing of OAuth. The
 * server starts without making a signing key (the key start is an OAuth bean), schedules no cleanup, and no request to
 * an OAuth path or to {@code /mcp}, with or without the bearer token, makes a row in an OAuth table or takes a number from
 * an OAuth counter. The shared context of {@link McpServerTest} is that installation. No test class of that context
 * turns OAuth on, so its schema is the one to read.
 */
@VeridgerKind("INT")
@McpServerTest
class OAuthOffWritesNothingTest {

    private static final List<String> OAUTH_TABLES = List.of("oauth_auth_code", "oauth_client", "oauth_refresh_token",
            "oauth_signing_key", "oauth_token_family");

    @Autowired
    private JdbcClient jdbc;

    private Map<String, Long> oauthState() {
        Map<String, Long> state = new TreeMap<>();
        for (String table : OAUTH_TABLES) {
            state.put(table, jdbc.sql("SELECT COUNT(*) FROM " + table).query(Long.class).single());
        }
        for (String counter : List.of("OAUTH_SIGNING_KEY", "OAUTH_AUTH_CODE")) {
            state.put(counter, jdbc.sql("SELECT issued_no FROM id_counter WHERE name = :name").param("name", counter)
                    .query(Long.class).single());
        }
        state.put("owner_audit OAUTH_*", jdbc.sql("SELECT COUNT(*) FROM owner_audit WHERE operation LIKE 'OAUTH%'")
                .query(Long.class).single());
        return state;
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-9659")
    @Test
    @DisplayName("OCV-08: with OAuth off the server has no signing key, and requests to every OAuth path and to /mcp, with and without the bearer token, leave every OAuth table empty and the OAuth counters at 0")
    void oauthOffWritesNothing(RawHttp http, Scenario scenario) {
        Map<String, Long> untouched = new TreeMap<>();
        OAUTH_TABLES.forEach(table -> untouched.put(table, 0L));
        untouched.put("OAUTH_SIGNING_KEY", 0L);
        untouched.put("OAUTH_AUTH_CODE", 0L);
        untouched.put("owner_audit OAUTH_*", 0L);
        assertThat(oauthState()).as("after the start").isEqualTo(untouched);

        Header token = Header.bearer(McpTestSettings.TOKEN);
        String registration = "{\"client_name\":\"Off\",\"redirect_uris\":[\"https://client.example.test/cb\"]}";
        for (Header[] headers : List.of(new Header[] {token}, new Header[0])) {
            http.postText("/oauth/register", registration, headers);
            http.postText("/oauth/token", "grant_type=authorization_code&code=x&client_id=oc_x", headers);
            http.postText("/oauth/revoke", "token=x&client_id=oc_x", headers);
            http.get("/.well-known/oauth-authorization-server", headers);
            http.get("/.well-known/jwks.json", headers);
            http.get("/.well-known/oauth-protected-resource", headers);
        }
        assertThat(http.callToolWithoutSession("ledger_projects", new Calls.Nothing(),
                Header.bearer("eyJhbGciOiJFZERTQSJ9.e30.c2ln")).status()).isEqualTo(401);
        String session = http.openSession(token);
        Args read = Args.of().with("_hostAttestation", scenario.actorWith("reader", "read"));
        RawHttp.Reply served = http.callTool(session, "ledger_projects", read, token);
        assertThat(served.status()).isEqualTo(200);
        assertThat(http.toolResult(served).isError()).as("the read is served").isNotEqualTo(Boolean.TRUE);

        assertThat(oauthState()).as("after the requests").isEqualTo(untouched);
    }
}
