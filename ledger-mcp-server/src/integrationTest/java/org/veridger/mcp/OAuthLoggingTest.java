// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.veridger.mcp.support.OAuthWire.JSON;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.mcp.support.McpOAuthContractTest;
import org.veridger.mcp.support.OAuthRows;
import org.veridger.mcp.support.OAuthWire;
import org.veridger.mcp.support.OAuthWire.Answer;
import org.veridger.testing.Logs;
import org.veridger.testplatform.database.TestSql;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the server and the framework write to the log while the OAuth endpoints answer, with the loggers of the
 * framework turned up: no client secret, authorization code, verifier or token.
 */
@VeridgerKind("INT")
@McpOAuthContractTest
@Isolated("changes the level and the appenders of loggers that the whole JVM shares")
class OAuthLoggingTest {

    @LocalServerPort
    private int port;

    private final JsonMapper json;
    private final TestSql jdbc;
    private final OAuthRows rows;

    OAuthLoggingTest(JsonMapper json, TestSql jdbc, Clock clock) {
        this.json = json;
        this.jdbc = jdbc;
        this.rows = new OAuthRows(jdbc, clock);
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-10740")
    @Test
    @DisplayName("With the framework logging at TRACE, no log line holds a secret, code, verifier or token")
    void theLogsHoldNoCredential() {
        Map<String, Level> levels = Map.of("org.springframework", Level.DEBUG, "org.springframework.security",
                Level.TRACE, "org.veridger", Level.DEBUG);
        Map<Logger, Level> before = new LinkedHashMap<>();
        levels.forEach((name, level) -> {
            Logger logger = Logs.logger(name);
            before.put(logger, logger.getLevel());
            logger.setLevel(level);
        });
        Logger root = Logs.logger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> log = new ListAppender<>();
        log.start();
        root.addAppender(log);
        List<String> credentials = new ArrayList<>();
        try {
            useEveryEndpoint(credentials);
        } finally {
            root.detachAppender(log);
            before.forEach(Logger::setLevel);
        }

        List<String> lines = List.copyOf(log.list).stream()
                .map(event -> event.getFormattedMessage() + (event.getThrowableProxy() == null ? ""
                        : ThrowableProxyUtil.asString(event.getThrowableProxy())))
                .toList();
        assertThat(lines).as("the framework logged the requests").anyMatch(line -> line.contains("/oauth/token"));
        assertThat(credentials).hasSizeGreaterThan(8)
                .allSatisfy(credential -> assertThat(lines).noneMatch(line -> line.contains(credential)));
    }

    /** Registers, exchanges, refreshes, revokes and is refused, and notes every credential that went over the wire. */
    private void useEveryEndpoint(List<String> credentials) {
        OAuthWire wire = new OAuthWire(port, json);
        Answer registered = wire.send("POST", "/oauth/register", JSON, "{\"redirect_uris\":[\"" + OAuthRows.REDIRECT
                + "\"],\"token_endpoint_auth_method\":\"client_secret_basic\"}");
        String clientId = wire.tree(registered).get("client_id").stringValue();
        try {
            useTheClient(wire, registered, clientId, credentials);
        } finally {
            OAuthRows.forget(jdbc, clientId);
        }
    }

    private void useTheClient(OAuthWire wire, Answer registered, String clientId, List<String> credentials) {
        String secret = wire.tree(registered).get("client_secret").stringValue();
        String basic = OAuthWire.basic(clientId, secret);
        String code = rows.code(clientId);
        credentials.addAll(List.of(secret, basic.substring("Basic ".length()), code, OAuthRows.VERIFIER));

        Map<String, String> exchange = Map.of("grant_type", "authorization_code", "code", code,
                "redirect_uri", OAuthRows.REDIRECT, "code_verifier", OAuthRows.VERIFIER);
        Answer issued = wire.post("/oauth/token", exchange, "Authorization", basic);
        assertThat(issued.status()).as(issued.body()).isEqualTo(200);
        String refresh = wire.tree(issued).get("refresh_token").stringValue();
        Answer refreshed = wire.post("/oauth/token",
                Map.of("grant_type", "refresh_token", "refresh_token", refresh), "Authorization", basic);
        assertThat(refreshed.status()).as(refreshed.body()).isEqualTo(200);
        for (Answer answer : List.of(issued, refreshed)) {
            credentials.add(wire.tree(answer).get("access_token").stringValue());
            credentials.add(wire.tree(answer).get("refresh_token").stringValue());
        }

        // refusals: a replayed code, a wrong secret, and the revocation of the newest token
        assertThat(wire.post("/oauth/token", exchange, "Authorization", basic).status()).isEqualTo(400);
        String wrong = "ocs_wrong-secret-of-the-logging-test";
        credentials.add(wrong);
        Map<String, String> form = new LinkedHashMap<>(exchange);
        form.put("client_id", clientId);
        form.put("client_secret", wrong);
        assertThat(wire.post("/oauth/token", form).status()).isEqualTo(401);
        assertThat(wire.post("/oauth/revoke",
                Map.of("token", wire.tree(refreshed).get("refresh_token").stringValue()),
                "Authorization", basic).status()).isEqualTo(200);
    }
}
