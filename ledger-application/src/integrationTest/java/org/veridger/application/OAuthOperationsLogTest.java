// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthAdminService.UpdateManualClientCommand;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.ClientCredentials;
import org.veridger.application.oauth.OAuthTokenService.RevokeRequest;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.application.oauth.OAuthTokenService.TokenRequest;
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.Logs;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAW-19: the OAuth paths write an operational log (registration, issue, refresh, revocation, replay and reuse detection)
 * that names clients, token families, authors and actors, and never a token, an authorization code, a handoff or a client
 * secret.
 */
@VeridgerKind("INT")
@LedgerServiceTest
@ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
class OAuthOperationsLogTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String ISSUER = "https://mcp.example.test";
    private static final String RESOURCE = "https://mcp.example.test/mcp";
    private static final String CALLBACK = "http://127.0.0.1:43210/oauth/callback";
    private static final TokenPolicy POLICY = TokenPolicy.of(ISSUER, RESOURCE, Duration.ofMinutes(15), Duration.ofDays(30));
    private static final String VERIFIER = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-operations-log";

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8446")
    @Test
    @DisplayName("OAW-19: registration, issue, refresh, refresh-token reuse, code replay, RFC 7009, owner and client revocation "
            + "are logged with their client and family IDs at INFO, DEBUG and WARN; no line carries a token, a code, a "
            + "handoff or a client secret")
    void oaw19_operationsAreLoggedWithoutSecrets(LedgerAppContext ctx, @TempDir Path temp) throws Exception {
        Logger logger = Logs.logger("org.veridger.application.oauth.OAuthOperationsLog");
        Level previous = logger.getLevel();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
        List<String> secrets = new ArrayList<>();
        try {
            OAuthKeyStore keys = ctx.bean(OAuthKeyStore.class);
            keys.selectActiveKey(ctx.bean(OAuthKeyBootstrapService.class)
                    .reconcileDatabase(keys.prepareOnDisk(temp.resolve("keys"))).keyId());
            OAuthAdminService admin = ctx.bean(OAuthAdminService.class);
            OAuthTokenService tokens = ctx.bean(OAuthTokenService.class);

            String clientId = ((DcrOutcome.Registered) admin.registerDynamicClient(new DcrRequest("Log Client",
                    List.of(CALLBACK), List.of("authorization_code", "refresh_token"), List.of("code"), "none"), Integer.MAX_VALUE))
                    .client().client().clientId();
            RegisteredClient confidential = admin.registerManualClient(new ManualClientCommand("Log Studio",
                    List.of("https://studio.example.test/cb"), OAuthClientAuthMethod.CLIENT_SECRET_POST), OWNER);
            secrets.add(Objects.requireNonNull(confidential.clientSecret()));
            admin.updateManualClient(new UpdateManualClientCommand(confidential.client().clientId(), "Renamed Studio",
                    List.of("https://studio.example.test/r/*")), OAuthAdminService.shown(confidential.client()), OWNER);

            // issue, refresh, reuse of the first refresh token
            String code = code(ctx, clientId, "oauth:log-a", secrets);
            TokenOutcome.Issued first = (TokenOutcome.Issued) tokens.exchange(exchange(clientId, code));
            String familyA = tokens.authenticateAccessToken(first.accessToken(), ISSUER, RESOURCE).orElseThrow().familyId();
            String firstRefresh = Objects.requireNonNull(first.refreshToken());
            TokenOutcome.Issued second = (TokenOutcome.Issued) tokens.exchange(refresh(clientId, firstRefresh));
            assertThat(tokens.exchange(refresh(clientId, firstRefresh))).isInstanceOf(TokenOutcome.Rejected.class);
            secrets.addAll(List.of(code, first.accessToken(), firstRefresh, second.accessToken(),
                    Objects.requireNonNull(second.refreshToken())));

            // replay of a used code
            assertThat(tokens.exchange(exchange(clientId, code))).isInstanceOf(TokenOutcome.Rejected.class);

            // RFC 7009 revocation, owner revocation, client revocation
            String codeB = code(ctx, clientId, "oauth:log-b", secrets);
            TokenOutcome.Issued third = (TokenOutcome.Issued) tokens.exchange(exchange(clientId, codeB));
            String familyB = tokens.authenticateAccessToken(third.accessToken(), ISSUER, RESOURCE).orElseThrow().familyId();
            secrets.addAll(List.of(codeB, third.accessToken(), Objects.requireNonNull(third.refreshToken())));
            tokens.revoke(new RevokeRequest(third.refreshToken(), "refresh_token",
                    new ClientCredentials(null, clientId, null), POLICY));
            String codeC = code(ctx, clientId, "oauth:log-c", secrets);
            TokenOutcome.Issued fourth = (TokenOutcome.Issued) tokens.exchange(exchange(clientId, codeC));
            String familyC = tokens.authenticateAccessToken(fourth.accessToken(), ISSUER, RESOURCE).orElseThrow().familyId();
            secrets.addAll(List.of(codeC, fourth.accessToken(), Objects.requireNonNull(fourth.refreshToken())));
            admin.revokeTokenFamily(familyC, OWNER);
            admin.revokeClient(clientId, OWNER);

            List<String> lines = events.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(lines).contains(
                    "oauth client " + clientId + " registered (DCR, auth method none) by dcr:anonymous",
                    "oauth client " + confidential.client().clientId()
                            + " registered (MANUAL, auth method client_secret_post) by passkey:owner",
                    "oauth client " + confidential.client().clientId()
                            + " updated (redirects 1) by passkey:owner",
                    "oauth token family " + familyA + " issued to client " + clientId
                            + " for oauth:log-a (scopes mcp:tools offline_access)",
                    "oauth token family " + familyA + " refreshed by client " + clientId,
                    "oauth refresh token used again by client " + clientId + ": token family " + familyA + " is revoked",
                    "oauth authorization code used again by client " + clientId + ": token family " + familyA + " is revoked",
                    "oauth token family " + familyB + " of client " + clientId + " revoked (TOKEN_REVOKED) by client:"
                            + clientId,
                    "oauth token family " + familyC + " of client " + clientId + " revoked (OWNER_REVOKED) by passkey:owner",
                    "oauth client " + clientId + " revoked by passkey:owner; token families revoked with it: 0");
            assertThat(levelOf(events, "refreshed by")).isEqualTo(Level.DEBUG);
            assertThat(levelOf(events, "refresh token used again")).isEqualTo(Level.WARN);
            assertThat(levelOf(events, "authorization code used again")).isEqualTo(Level.WARN);
            assertThat(levelOf(events, "issued to client")).isEqualTo(Level.INFO);
            for (String line : lines) {
                for (String secret : secrets) {
                    assertThat(line).doesNotContain(secret);
                }
                assertThat(line).doesNotContain("Log Client").doesNotContain("Log Studio")
                        .doesNotContain("Renamed Studio");
            }
        } finally {
            logger.detachAppender(events);
            logger.setLevel(previous);
        }
    }

    private static Level levelOf(ListAppender<ILoggingEvent> events, String text) {
        return events.list.stream().filter(event -> event.getFormattedMessage().contains(text)).findFirst()
                .orElseThrow().getLevel();
    }

    /** Approves a consent and redeems its handoff; the handoff is a secret of the flow as well. */
    private static String code(LedgerAppContext ctx, String clientId, String author, List<String> secrets) throws Exception {
        OAuthConsentService consent = ctx.bean(OAuthConsentService.class);
        AuthorizeQuery query = new AuthorizeQuery(clientId, CALLBACK, "code", "st", challenge(), "S256", null,
                "mcp:tools offline_access", RESOURCE);
        ApprovalHandoff handoff = consent.approve(new ApproveCommand(query, author, List.of(), null),
                OWNER);
        secrets.add(handoff.rawHandoff());
        return queryParams(consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri()).get("code");
    }

    private static TokenRequest exchange(String clientId, String code) {
        return new TokenRequest("authorization_code", code, CALLBACK, VERIFIER, null, RESOURCE, null,
                new ClientCredentials(null, clientId, null), POLICY);
    }

    private static TokenRequest refresh(String clientId, String refreshToken) {
        return new TokenRequest("refresh_token", null, null, null, refreshToken, RESOURCE, null,
                new ClientCredentials(null, clientId, null), POLICY);
    }

    private static String challenge() throws Exception {
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(VERIFIER.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha);
    }

    private static Map<String, String> queryParams(String uriText) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : URI.create(uriText).getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }
}
