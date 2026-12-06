// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.DcrOutcome;
import org.veridger.application.oauth.OAuthAdminService.DcrRequest;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthConsentService.ApprovalHandoff;
import org.veridger.application.oauth.OAuthConsentService.ApproveCommand;
import org.veridger.application.oauth.OAuthConsentService.AuthorizeQuery;
import org.veridger.application.oauth.OAuthConsentService.CompletedRedirect;
import org.veridger.application.oauth.OAuthConsentService.ProjectGrantSelection;
import org.veridger.application.oauth.OAuthKeyBootstrapService;
import org.veridger.application.oauth.OAuthKeyStore;
import org.veridger.application.oauth.OAuthKeyStore.LoadedKey;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthPruner;
import org.veridger.application.oauth.OAuthTokenService;
import org.veridger.application.oauth.OAuthTokenService.AuthenticatedOAuthCaller;
import org.veridger.application.oauth.OAuthTokenService.ClientCredentials;
import org.veridger.application.oauth.OAuthTokenService.RevokeOutcome;
import org.veridger.application.oauth.OAuthTokenService.RevokeRequest;
import org.veridger.application.oauth.OAuthTokenService.TokenOutcome;
import org.veridger.application.oauth.OAuthTokenService.TokenPolicy;
import org.veridger.application.oauth.OAuthTokenService.TokenRequest;
import org.veridger.application.support.HeldTransaction;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.Parallel;
import org.veridger.application.support.Scenario;
import org.veridger.application.support.TestClock;
import org.veridger.application.write.SaveService;
import org.veridger.application.write.WhoamiService;
import org.veridger.application.write.WriteResult.SaveResult;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.context.CallerScope;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.error.ValidationException;
import org.veridger.domain.model.OAuthSigningKey;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.Channel;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.OwnerIdentity;
import org.veridger.testing.database.LockWaits;

@LedgerServiceTest
class OAuthApplicationFlowTest {

    private static final OwnerIdentity OWNER = OwnerIdentity.of("passkey:owner");
    private static final String ISSUER = "https://mcp.example.test";
    private static final String RESOURCE_URI = "https://mcp.example.test/mcp";
    private static final TokenPolicy POLICY = new TokenPolicy(ISSUER, RESOURCE_URI, Duration.ofMinutes(15),
            Duration.ofDays(30));

    private static String pkceChallenge(String verifier) throws Exception {
        byte[] sha = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(sha);
    }

    private static Map<String, String> queryParams(String uriText) {
        URI uri = URI.create(uriText);
        Map<String, String> out = new LinkedHashMap<>();
        for (String pair : uri.getRawQuery().split("&")) {
            int eq = pair.indexOf('=');
            out.put(URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8),
                    URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8));
        }
        return out;
    }

    @Test
    @DisplayName("OAUTH-APP-01: OAuth 2.1 full application flow: disk key bootstrap, DCR, consent with initial grants, handoff, PKCE S256 exchange, CallerScope whoami/save, refresh rotation, reuse detection, and revocation")
    void fullOAuthLifecycleAndReuseRevocation(Scenario s, @TempDir Path tempDir) throws Exception {
        OAuthKeyStore keyStore = s.bean(OAuthKeyStore.class);
        OAuthKeyBootstrapService bootstrap = s.bean(OAuthKeyBootstrapService.class);
        OAuthAdminService admin = s.bean(OAuthAdminService.class);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        OAuthTokenService tokenService = s.bean(OAuthTokenService.class);
        OAuthTokenRepository tokenRepo = s.bean(OAuthTokenRepository.class);
        WhoamiService whoami = s.bean(WhoamiService.class);
        SaveService save = s.bean(SaveService.class);

        Path keyDir = tempDir.resolve("oauth-keys");
        List<LoadedKey> diskKeys = keyStore.prepareOnDisk(keyDir);
        OAuthSigningKey activeKey = bootstrap.reconcileDatabase(diskKeys);
        keyStore.selectActiveKey(activeKey.keyId());
        assertThat(keyStore.toJwks(bootstrap.listVerifyingKeys())).anySatisfy(jwk -> {
            assertThat(jwk.kty()).isEqualTo("OKP");
            assertThat(jwk.crv()).isEqualTo("Ed25519");
            assertThat(jwk.alg()).isEqualTo("EdDSA");
            assertThat(jwk.kid()).isEqualTo(activeKey.keyId());
        });

        // Dynamic Client Registration (public PKCE client)
        String redirectUri = "http://127.0.0.1:43210/oauth/callback";
        DcrOutcome dcr = admin.registerDynamicClient(new DcrRequest("Remote Test Client", List.of(redirectUri),
                List.of("authorization_code", "refresh_token"), List.of("code"), "none"), 100);
        assertThat(dcr).isInstanceOf(DcrOutcome.Registered.class);
        String clientId = ((DcrOutcome.Registered) dcr).client().client().clientId();

        // Consent approval with initial project grants + plaintext-free handoff
        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-testverifier";
        String challenge = pkceChallenge(verifier);
        AuthorizeQuery query = new AuthorizeQuery(clientId, redirectUri, "code", "state-xyz", challenge, "S256",
                "HTTPS://MCP.EXAMPLE.TEST:443/mcp/", "mcp:tools offline_access", RESOURCE_URI);
        String oauthAuthor = "oauth:app-" + UUID.randomUUID().toString().substring(0, 8);

        ApprovalHandoff handoff = consent.approve(new ApproveCommand(
                query,
                oauthAuthor,
                List.of(new ProjectGrantSelection(s.projectId(), List.of("issue", "task"))),
                "Approved in test"), OWNER);
        assertThat(handoff.authorId().value()).isEqualTo(oauthAuthor);
        assertThat(handoff.issuedGrants()).isEqualTo(2);

        // Wrong owner cannot redeem handoff; matching owner redeems once
        assertThatThrownBy(() -> consent.completeHandoff(handoff.rawHandoff(), OwnerIdentity.of("passkey:intruder")))
                .isInstanceOf(ValidationException.class);
        CompletedRedirect completed = consent.completeHandoff(handoff.rawHandoff(), OWNER);
        assertThatThrownBy(() -> consent.completeHandoff(handoff.rawHandoff(), OWNER))
                .isInstanceOf(ValidationException.class);

        Map<String, String> callbackParams = queryParams(completed.locationUri());
        assertThat(callbackParams.get("state")).isEqualTo("state-xyz");
        String authCode = callbackParams.get("code");
        assertThat(authCode).isNotBlank();

        // Wrong PKCE verifier rejected without consuming code
        TokenOutcome badPkce = tokenService.exchange(new TokenRequest("authorization_code", authCode, redirectUri,
                "wrong-verifier-that-is-at-least-43-characters-long-12345", null, RESOURCE_URI, null,
                new ClientCredentials(null, clientId, null), POLICY));
        assertThat(badPkce).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));

        // Valid PKCE S256 exchange succeeds
        TokenOutcome issuedOutcome = tokenService.exchange(new TokenRequest("authorization_code", authCode,
                redirectUri, verifier, null, RESOURCE_URI, null, new ClientCredentials(null, clientId, null), POLICY));
        assertThat(issuedOutcome).isInstanceOf(TokenOutcome.Issued.class);
        TokenOutcome.Issued tokens1 = (TokenOutcome.Issued) issuedOutcome;

        AuthenticatedOAuthCaller verifiedCaller = tokenService
                .authenticateAccessToken(tokens1.accessToken(), ISSUER, RESOURCE_URI)
                .orElseThrow();
        assertThat(verifiedCaller.authorId()).isEqualTo(AuthorId.of(oauthAuthor));

        // CallerScope enables both ledger_whoami and WriteGate writes without _hostAttestation
        WhoamiService.Whoami whoamiResult = CallerScope.callAs(verifiedCaller.authorId(),
                () -> whoami.whoami(null, Channel.AUTHOR));
        assertThat(whoamiResult.author()).isEqualTo(oauthAuthor);
        assertThat(whoamiResult.grants()).hasSize(2);

        SaveResult savedIssue = CallerScope.callAs(verifiedCaller.authorId(),
                () -> save.save(null, s.create("issue", s.issueId(1), s.issueFields("Created via OAuth CallerScope"))));
        assertThat(savedIssue.id()).isEqualTo(s.issueId(1));

        // Outside CallerScope without _hostAttestation still throws HOST_ATTESTATION_REQUIRED
        assertThatThrownBy(() -> whoami.whoami(null, Channel.AUTHOR))
                .isInstanceOfSatisfying(TrustException.class,
                        ex -> assertThat(ex.code()).isEqualTo(TrustCode.HOST_ATTESTATION_REQUIRED));

        // Refresh token rotation issues a new refresh token
        TokenOutcome refreshedOutcome = tokenService.exchange(new TokenRequest("refresh_token", null, null, null,
                tokens1.refreshToken(), RESOURCE_URI, null, new ClientCredentials(null, clientId, null), POLICY));
        assertThat(refreshedOutcome).isInstanceOf(TokenOutcome.Issued.class);
        TokenOutcome.Issued tokens2 = (TokenOutcome.Issued) refreshedOutcome;
        assertThat(tokens2.refreshToken()).isNotEqualTo(tokens1.refreshToken());

        // Replaying the rotated refresh token revokes the entire token family as REUSE_DETECTED!
        TokenOutcome reuseAttempt = tokenService.exchange(new TokenRequest("refresh_token", null, null, null,
                tokens1.refreshToken(), RESOURCE_URI, null, new ClientCredentials(null, clientId, null), POLICY));
        assertThat(reuseAttempt).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(tokenRepo.findFamily(verifiedCaller.familyId()).orElseThrow().revocationReason())
                .isEqualTo(OAuthRevocationReason.REUSE_DETECTED);

        // Immediately after family revocation, even a non-expired JWT is rejected by readOnly authenticateAccessToken!
        assertThat(tokenService.authenticateAccessToken(tokens2.accessToken(), ISSUER, RESOURCE_URI)).isEmpty();
    }

    @Test
    @DisplayName("OAUTH-APP-02: confidential client Basic/Post auth, RFC 7009 revocation, owner audit lock order, and retention pruning")
    void confidentialClientRevocationLockOrderAndPruning(Scenario s, @TempDir Path tempDir) throws Exception {
        OAuthKeyStore keyStore = s.bean(OAuthKeyStore.class);
        OAuthKeyBootstrapService bootstrap = s.bean(OAuthKeyBootstrapService.class);
        OAuthAdminService admin = s.bean(OAuthAdminService.class);
        OAuthConsentService consent = s.bean(OAuthConsentService.class);
        OAuthTokenService tokenService = s.bean(OAuthTokenService.class);
        OAuthPruner pruner = s.bean(OAuthPruner.class);
        TestClock clock = s.bean(TestClock.class);

        List<LoadedKey> diskKeys = keyStore.prepareOnDisk(tempDir.resolve("oauth-keys-2"));
        OAuthSigningKey activeKey = bootstrap.reconcileDatabase(diskKeys);
        keyStore.selectActiveKey(activeKey.keyId());

        RegisteredClient confidential = admin.registerManualClient(
                new ManualClientCommand("Confidential Remote App", List.of("https://client.example.test/cb"),
                        OAuthClientAuthMethod.CLIENT_SECRET_BASIC),
                OWNER);
        assertThat(confidential.clientSecret()).startsWith("ocs_");

        String verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk-confidential";
        AuthorizeQuery query = new AuthorizeQuery(confidential.client().clientId(), "https://client.example.test/cb",
                "code", "st-2", pkceChallenge(verifier), "S256", null, null, RESOURCE_URI);
        ApprovalHandoff handoff = consent.approve(
                new ApproveCommand(query, null, List.of(), null), OWNER);
        String code = queryParams(consent.completeHandoff(handoff.rawHandoff(), OWNER).locationUri()).get("code");

        String basicHeader = "Basic " + Base64.getEncoder().encodeToString(
                (confidential.client().clientId() + ":" + confidential.clientSecret()).getBytes(StandardCharsets.UTF_8));
        TokenOutcome issued = tokenService.exchange(new TokenRequest("authorization_code", code,
                "https://client.example.test/cb", verifier, null, null, null,
                new ClientCredentials(basicHeader, null, null), POLICY));
        assertThat(issued).isInstanceOf(TokenOutcome.Issued.class);
        TokenOutcome.Issued pair = (TokenOutcome.Issued) issued;

        // RFC 7009 revoke cuts off access token immediately
        RevokeOutcome revoked = tokenService.revoke(new RevokeRequest(pair.refreshToken(), "refresh_token",
                new ClientCredentials(basicHeader, null, null), POLICY));
        assertThat(revoked).isEqualTo(new RevokeOutcome.Succeeded());
        assertThat(tokenService.authenticateAccessToken(pair.accessToken(), ISSUER, RESOURCE_URI)).isEmpty();

        // Advance clock past retention and prune
        clock.set(clock.instant().plus(Duration.ofDays(2)));
        OAuthPruner.Run pruneRun = pruner.prune(Duration.ofHours(1));
        assertThat(pruneRun.deletedCodes()).isGreaterThanOrEqualTo(1);
        assertThat(pruneRun.deletedFamilies()).isGreaterThanOrEqualTo(1);

        // Owner revocations take Counter.OWNER_AUDIT first: while they wait for it they hold neither the row of the
        // client nor that of a family, so a third connection can lock both without waiting
        String client = OAuthFlows.publicClient(s, "https://client.example.test/lock-order");
        String firstFamily = liveFamilyAfterExchange(s, client, "https://client.example.test/lock-order");
        HeldTransaction<Integer> counterHold = holdOwnerAuditCounter(s);
        int holder = counterHold.awaitHeld();
        var familyRevocation = Parallel.start(() -> admin.revokeTokenFamily(firstFamily, OWNER));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        assertThat(lockWithoutWaiting(s, "oauth_token_family", "family_id", firstFamily))
                .as("the family row while the family revocation waits for the audit counter").isEqualTo(1);
        counterHold.release();
        assertThat(familyRevocation.get().familyId()).isEqualTo(firstFamily);
        assertThat(tokenRepo(s).findFamily(firstFamily).orElseThrow().revocationReason())
                .isEqualTo(OAuthRevocationReason.OWNER_REVOKED);

        String secondFamily = liveFamilyAfterExchange(s, client, "https://client.example.test/lock-order");
        counterHold = holdOwnerAuditCounter(s);
        holder = counterHold.awaitHeld();
        var clientRevocation = Parallel.start(() -> admin.revokeClient(client, OWNER));
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        assertThat(lockWithoutWaiting(s, "oauth_client", "client_id", client))
                .as("the client row while the client revocation waits for the audit counter").isEqualTo(1);
        assertThat(lockWithoutWaiting(s, "oauth_token_family", "family_id", secondFamily))
                .as("the family row while the client revocation waits for the audit counter").isEqualTo(1);
        counterHold.release();
        assertThat(clientRevocation.get()).as("families the client revocation revoked").isEqualTo(1);
        assertThat(tokenRepo(s).findFamily(secondFamily).orElseThrow().revocationReason())
                .isEqualTo(OAuthRevocationReason.CLIENT_REVOKED);
    }

    private static OAuthTokenRepository tokenRepo(Scenario s) {
        return s.bean(OAuthTokenRepository.class);
    }

    private static HeldTransaction<Integer> holdOwnerAuditCounter(Scenario s) {
        return HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("UPDATE id_counter SET issued_no = issued_no WHERE name = 'OWNER_AUDIT'").update());
    }

    /** Locks the row from a connection of its own with {@code NOWAIT}: fails at once if another transaction holds it. */
    private static int lockWithoutWaiting(Scenario s, String table, String key, String id) {
        return s.ctx().tx(() -> s.ctx().jdbc().sql("SELECT " + key + " FROM " + table + " WHERE " + key
                + " = :id FOR UPDATE NOWAIT").param("id", id).query(String.class).list().size());
    }

    private static String liveFamilyAfterExchange(Scenario s, String clientId, String redirect) {
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, redirect, null));
        assertThat(OAuthFlows.exchange(s, clientId, code, redirect, OAuthFlows.VERIFIER, null))
                .isInstanceOf(TokenOutcome.Issued.class);
        return tokenRepo(s).findLiveFamilies(s.bean(TestClock.class).instant()).stream()
                .filter(family -> family.clientId().equals(clientId))
                .map(OAuthTokenFamily::familyId)
                .reduce((a, b) -> { throw new AssertionError("more than one live family of " + clientId); })
                .orElseThrow();
    }
}
