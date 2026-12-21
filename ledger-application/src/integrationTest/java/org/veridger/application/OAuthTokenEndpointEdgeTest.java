// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.veridger.application.oauth.OAuthAccessTokenCodec;
import org.veridger.application.oauth.OAuthAdminService;
import org.veridger.application.oauth.OAuthAdminService.ManualClientCommand;
import org.veridger.application.oauth.OAuthAdminService.RegisteredClient;
import org.veridger.application.oauth.OAuthConsentService;
import org.veridger.application.oauth.OAuthProtocolError;
import org.veridger.application.oauth.OAuthTokenService;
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
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.testing.database.LockWaits;

/**
 * OAP-13: the token endpoint, the revocation endpoint and the access-token check refuse each malformed or foreign input
 * with the error RFC 6749, RFC 7009 and RFC 6750 name for it, authenticate a confidential client by exactly one method,
 * and settle two requests that race on one code or one refresh token so that one wins and the token family of a reused
 * credential is revoked.
 */
@LedgerServiceTest
class OAuthTokenEndpointEdgeTest {

    private static final String REDIRECT = "https://client.example.test/cb";
    private static final TokenPolicy POLICY = OAuthFlows.POLICY;
    private static final Duration ACCESS = POLICY.accessTokenTtl();

    private static OAuthTokenService tokens(Scenario s) {
        return s.bean(OAuthTokenService.class);
    }

    private static RegisteredClient confidential(Scenario s, OAuthClientAuthMethod method) {
        return s.bean(OAuthAdminService.class).registerManualClient(new ManualClientCommand(
                "Edge Client " + UUID.randomUUID(), List.of(REDIRECT), method), OAuthFlows.OWNER);
    }

    private static String basic(String id, String secret) {
        String pair = URLEncoder.encode(id, StandardCharsets.UTF_8) + ":" + URLEncoder.encode(secret,
                StandardCharsets.UTF_8);
        return "Basic " + Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8));
    }

    private static TokenRequest codeRequest(@Nullable String code, @Nullable String verifier, @Nullable String redirect,
            @Nullable String resource, @Nullable String scope, @Nullable ClientCredentials credentials,
            @Nullable TokenPolicy policy) {
        return new TokenRequest("authorization_code", code, redirect, verifier, null, resource, scope, credentials,
                policy);
    }

    private static TokenRequest refreshRequest(@Nullable String refreshToken, @Nullable String resource,
            @Nullable String scope, @Nullable ClientCredentials credentials) {
        return new TokenRequest("refresh_token", null, null, null, refreshToken, resource, scope, credentials, POLICY);
    }

    private static ClientCredentials publicCredentials(String clientId) {
        return new ClientCredentials(null, clientId, null);
    }

    private static OAuthTokenFamily family(Scenario s, String familyId) {
        return s.bean(OAuthTokenRepository.class).findFamily(familyId).orElseThrow();
    }

    private static String familyOf(Scenario s, String accessToken) {
        return tokens(s).authenticateAccessToken(accessToken, POLICY).orElseThrow().familyId();
    }

    private static <T> T outcome(Future<T> future) throws Exception {
        try {
            return future.get(60, TimeUnit.SECONDS);
        } catch (ExecutionException failure) {
            throw new AssertionError("the operation failed", failure.getCause());
        }
    }

    @Test
    @DisplayName("OAP-13: a token or revocation request without its required parts is invalid_request, an unknown grant type unsupported_grant_type, and missing credentials invalid_client")
    void malformedRequests(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        ClientCredentials client = publicCredentials(clientId);
        OAuthTokenService service = tokens(s);

        assertThat(Stream.of(null,
                new TokenRequest("authorization_code", "c", REDIRECT, OAuthFlows.VERIFIER, null, null, null, client, null),
                new TokenRequest(null, "c", REDIRECT, OAuthFlows.VERIFIER, null, null, null, client, POLICY),
                new TokenRequest(" ", "c", REDIRECT, OAuthFlows.VERIFIER, null, null, null, client, POLICY),
                codeRequest(" ", OAuthFlows.VERIFIER, REDIRECT, null, null, client, POLICY),
                codeRequest(null, OAuthFlows.VERIFIER, REDIRECT, null, null, client, POLICY),
                codeRequest("c", null, REDIRECT, null, null, client, POLICY),
                codeRequest("c", "too-short", REDIRECT, null, null, client, POLICY),
                codeRequest("c", OAuthFlows.VERIFIER, null, null, null, client, POLICY),
                codeRequest("c", OAuthFlows.VERIFIER, " ", null, null, client, POLICY),
                refreshRequest(null, null, null, client),
                refreshRequest(" ", null, null, client))
                .map(service::exchange))
                .allSatisfy(result -> assertThat(result)
                        .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_REQUEST)));
        assertThat(service.exchange(new TokenRequest("password", null, null, null, null, null, null, client, POLICY)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.UNSUPPORTED_GRANT_TYPE));
        assertThat(service.exchange(codeRequest("c", OAuthFlows.VERIFIER, REDIRECT, null, null, null, POLICY)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT));
        assertThat(service.exchange(codeRequest("unknown-code", OAuthFlows.VERIFIER, REDIRECT, null, null, client,
                POLICY))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(service.exchange(refreshRequest("unknown-refresh", null, null, client)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));

        assertThat(Stream.of(null, new RevokeRequest("t", null, client, null), new RevokeRequest(null, null, client,
                POLICY), new RevokeRequest(" ", null, client, POLICY)).map(service::revoke))
                .allSatisfy(result -> assertThat(result)
                        .isEqualTo(new RevokeOutcome.Rejected(OAuthProtocolError.INVALID_REQUEST)));
        assertThat(service.revoke(new RevokeRequest("t", null, null, POLICY)))
                .isEqualTo(new RevokeOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT));
    }

    @Test
    @DisplayName("OAP-13: a confidential client authenticates by exactly one method with its secret; two methods, a malformed Basic header, another id in the form, a wrong method or secret, and a revoked client are refused")
    void clientAuthentication(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        RegisteredClient basicClient = confidential(s, OAuthClientAuthMethod.CLIENT_SECRET_BASIC);
        RegisteredClient postClient = confidential(s, OAuthClientAuthMethod.CLIENT_SECRET_POST);
        String basicId = basicClient.client().clientId();
        String postId = postClient.client().clientId();
        OAuthTokenService service = tokens(s);
        String basicSecret = Objects.requireNonNull(basicClient.clientSecret());
        String postSecret = Objects.requireNonNull(postClient.clientSecret());
        String header = basic(basicId, basicSecret);

        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(header, null, null))))
                .as("authenticated by Basic, then the unknown refresh token is the refusal")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(header, " " + basicId + " ", null))))
                .as("the same id in the form beside Basic")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(null, postId, postSecret))))
                .as("authenticated by the form secret")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));

        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(header, " ", " "))))
                .as("a blank form id and secret beside Basic are not a second method")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(header, null, basicSecret))))
                .as("two methods").isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_REQUEST));
        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(header, "oc_other", null))))
                .as("another id in the form").isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_REQUEST));

        String invalidUtf8 = "Basic " + Base64.getEncoder().encodeToString(new byte[] {(byte) 0xC3, 0x28, ':', 'x'});
        assertThat(Stream.of("Basic", "Bearer abcdefgh", "Basic %%%", invalidUtf8,
                "Basic " + Base64.getEncoder().encodeToString("no-colon".getBytes(StandardCharsets.UTF_8)),
                "Basic " + Base64.getEncoder().encodeToString(":secret".getBytes(StandardCharsets.UTF_8)),
                "Basic " + Base64.getEncoder().encodeToString("id:".getBytes(StandardCharsets.UTF_8)),
                "Basic " + Base64.getEncoder().encodeToString("%zz:secret".getBytes(StandardCharsets.UTF_8)),
                "Basic " + Base64.getEncoder().encodeToString("id:%zz".getBytes(StandardCharsets.UTF_8)),
                basic(basicId, "wrong-secret"),
                basic(postId, postSecret))
                .map(value -> service.exchange(refreshRequest("unknown", null, null,
                        new ClientCredentials(value, null, null)))))
                .allSatisfy(result -> assertThat(result)
                        .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT)));
        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(" ", postId, postClient.clientSecret()))))
                .as("a blank Basic header is no Basic authentication")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(Stream.of(new ClientCredentials(null, null, null), new ClientCredentials(null, " ", "secret"),
                new ClientCredentials(null, postId, " "),
                new ClientCredentials(null, basicId, null), new ClientCredentials(null, "oc_unknown", "secret"))
                .map(credentials -> service.exchange(refreshRequest("unknown", null, null, credentials))))
                .allSatisfy(result -> assertThat(result)
                        .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT)));

        s.bean(OAuthAdminService.class).revokeClient(basicId, OAuthFlows.OWNER);
        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(header, null, null))))
                .as("a revoked client").isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT));
    }

    @Test
    @DisplayName("OAP-13: a code or refresh exchange for another resource is invalid_target, for a scope it was not granted invalid_scope, and a refresh of an expired family or of another client invalid_grant")
    void targetsScopesAndFamilies(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        ClientCredentials client = publicCredentials(clientId);
        OAuthTokenService service = tokens(s);
        TokenPolicy otherServer = new TokenPolicy(OAuthFlows.ISSUER, "https://other.example.test/mcp",
                POLICY.accessTokenTtl(), POLICY.refreshTokenTtl());

        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT,
                "https://other.example.test/mcp", null, client, POLICY)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, "not a uri", null, client,
                POLICY))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, null, null, client,
                otherServer))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, null, null, client,
                new TokenPolicy(OAuthFlows.ISSUER, "not a uri", POLICY.accessTokenTtl(), POLICY.refreshTokenTtl()))))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, null, "mcp:admin", client,
                POLICY))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_SCOPE));
        TokenOutcome.Issued issued = (TokenOutcome.Issued) service.exchange(codeRequest(code, OAuthFlows.VERIFIER,
                REDIRECT, " ", null, client, POLICY));
        assertThat(issued.refreshToken()).isNotNull();
        String refreshToken = Objects.requireNonNull(issued.refreshToken());
        String familyId = familyOf(s, issued.accessToken());

        assertThat(service.exchange(refreshRequest(refreshToken, "https://other.example.test/mcp", null,
                client))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(refreshRequest(refreshToken, null, "mcp:admin", client)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_SCOPE));
        String otherClient = OAuthFlows.publicClient(s, REDIRECT);
        assertThat(service.exchange(refreshRequest(refreshToken, null, null, publicCredentials(otherClient))))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));

        TestClock clock = s.bean(TestClock.class);
        String late = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        clock.set(clock.instant().plus(OAuthConsentService.AUTH_CODE_TTL).plusSeconds(1));
        assertThat(service.exchange(codeRequest(late, OAuthFlows.VERIFIER, REDIRECT, null, null, client, POLICY)))
                .as("an expired code").isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        clock.set(clock.instant().plus(POLICY.refreshTokenTtl()).plusSeconds(1));
        assertThat(service.exchange(refreshRequest(refreshToken, null, null, client)))
                .as("the family expired").isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(family(s, familyId).revokedAt()).isNull();
    }

    @Test
    @DisplayName("OAP-13: revocation revokes a refresh token or an access token of the calling client only; a foreign, unknown or unverifiable token is answered with success and changes nothing")
    void revocation(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        OAuthTokenService service = tokens(s);
        TokenOutcome.Issued first = OAuthFlows.issued(s, REDIRECT, null);
        String firstClient = tokens(s).authenticateAccessToken(first.accessToken(), POLICY).orElseThrow().clientId();
        TokenOutcome.Issued second = OAuthFlows.issued(s, REDIRECT, null);
        String secondClient = tokens(s).authenticateAccessToken(second.accessToken(), POLICY).orElseThrow().clientId();
        String firstFamily = familyOf(s, first.accessToken());
        String secondFamily = familyOf(s, second.accessToken());
        TokenPolicy unusableResource = new TokenPolicy(OAuthFlows.ISSUER, "not a uri", POLICY.accessTokenTtl(),
                POLICY.refreshTokenTtl());

        for (RevokeRequest foreign : List.of(
                new RevokeRequest(second.refreshToken(), null, publicCredentials(firstClient), POLICY),
                new RevokeRequest(second.accessToken(), null, publicCredentials(firstClient), POLICY),
                new RevokeRequest("not-a-token", null, publicCredentials(firstClient), POLICY),
                new RevokeRequest(second.accessToken(), null, publicCredentials(secondClient), unusableResource))) {
            assertThat(service.revoke(foreign)).isEqualTo(new RevokeOutcome.Succeeded());
        }
        assertThat(family(s, secondFamily).revokedAt()).isNull();
        assertThat(family(s, firstFamily).revokedAt()).isNull();

        assertThat(service.revoke(new RevokeRequest(" " + second.accessToken() + " ", "access_token",
                publicCredentials(secondClient), POLICY))).isEqualTo(new RevokeOutcome.Succeeded());
        assertThat(family(s, secondFamily).revocationReason()).isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
        assertThat(family(s, firstFamily).revokedAt()).isNull();
    }

    @Test
    @DisplayName("OAP-13: an access token is refused when it is blank, when the resource is unusable, when its family is unknown, revoked, of another client or of another author, and when its client is revoked; the family check answers the same")
    void accessTokenChecks(Scenario s, @TempDir Path keys) {
        OAuthFlows.installKey(s, keys);
        OAuthTokenService service = tokens(s);
        TokenOutcome.Issued issued = OAuthFlows.issued(s, REDIRECT, null);
        OAuthTokenService.AuthenticatedOAuthCaller caller = service.authenticateAccessToken(issued.accessToken(),
                POLICY).orElseThrow();
        OAuthAccessTokenCodec codec = s.bean(OAuthAccessTokenCodec.class);
        Instant now = s.bean(TestClock.class).instant();
        Instant later = now.plus(Duration.ofMinutes(10));

        assertThat(service.authenticateAccessToken(null, POLICY)).isEmpty();
        assertThat(service.authenticateAccessToken(" ", POLICY)).isEmpty();
        assertThat(service.authenticateAccessToken(issued.accessToken(), OAuthFlows.ISSUER, "not a uri")).isEmpty();
        assertThat(service.authenticateAccessToken(codec.mint(OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI,
                caller.authorId(), caller.clientId(), UUID.randomUUID().toString(), "mcp:tools", now, later), POLICY))
                .as("unknown family").isEmpty();
        assertThat(service.authenticateAccessToken(codec.mint(OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI,
                caller.authorId(), "oc_someone_else", caller.familyId(), "mcp:tools", now, later), POLICY))
                .as("another client").isEmpty();
        assertThat(service.authenticateAccessToken(codec.mint(OAuthFlows.ISSUER, OAuthFlows.RESOURCE_URI,
                AuthorId.of("oauth:someone-else"), caller.clientId(), caller.familyId(), "mcp:tools", now, later),
                POLICY)).as("another author").isEmpty();

        assertThat(service.isFamilyLive(caller.familyId(), ACCESS)).isTrue();
        assertThat(service.isFamilyLive(null, ACCESS)).isFalse();
        assertThat(service.isFamilyLive(" ", ACCESS)).isFalse();
        assertThat(service.isFamilyLive(UUID.randomUUID().toString(), ACCESS)).isFalse();

        TokenOutcome.Issued other = OAuthFlows.issued(s, REDIRECT, null);
        String otherFamily = familyOf(s, other.accessToken());
        s.bean(OAuthTokenRepository.class).revokeFamily(otherFamily, now, "test", OAuthRevocationReason.TOKEN_REVOKED);
        assertThat(service.isFamilyLive(otherFamily, ACCESS)).isFalse();
        assertThat(service.authenticateAccessToken(other.accessToken(), POLICY)).isEmpty();

        s.bean(OAuthAdminService.class).revokeClient(caller.clientId(), OAuthFlows.OWNER);
        s.ctx().jdbc().sql("UPDATE oauth_token_family SET revoked_at = NULL, revoked_by = NULL, "
                + "revocation_reason = NULL WHERE family_id = :id").param("id", caller.familyId()).update();
        assertThat(service.authenticateAccessToken(issued.accessToken(), POLICY)).as("a revoked client").isEmpty();
        assertThat(service.isFamilyLive(caller.familyId(), ACCESS)).as("a live family of a revoked client").isFalse();
    }

    @Test
    @DisplayName("OAP-13: two exchanges of one code that meet on its row end with one token family, which the second one revokes as a replay")
    void codeExchangedTwiceAtOnce(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        String code = OAuthFlows.approvedCode(s, OAuthFlows.query(clientId, REDIRECT, null));
        HeldTransaction<Integer> codeRow = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT id FROM oauth_auth_code WHERE code_hash = :hash FOR UPDATE")
                .param("hash", Sha256.ofText(code).hex()).query(Long.class).list().size());
        int holder = codeRow.awaitHeld();
        Future<TokenOutcome> first = Parallel.start(() -> OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null));
        int firstPid = waiterForHolder(s, holder);
        Future<TokenOutcome> second = Parallel.start(() -> OAuthFlows.exchange(s, clientId, code, REDIRECT,
                OAuthFlows.VERIFIER, null));
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> second.isDone() || LockWaits.waitingFor(s.ctx().jdbc(), firstPid) > 0);
        codeRow.release();

        List<TokenOutcome> outcomes = List.of(outcome(first), outcome(second));
        assertThat(outcomes).containsOnlyOnce(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        TokenOutcome.Issued issued = outcomes.stream().filter(TokenOutcome.Issued.class::isInstance)
                .map(TokenOutcome.Issued.class::cast).findFirst().orElseThrow();
        assertThat(tokens(s).authenticateAccessToken(issued.accessToken(), POLICY)).isEmpty();
        assertThat(s.ctx().jdbc().sql("SELECT revocation_reason FROM oauth_token_family f JOIN oauth_auth_code c "
                + "ON c.family_id = f.family_id WHERE c.code_hash = :hash").param("hash", Sha256.ofText(code).hex())
                .query(String.class).single()).isEqualTo(OAuthRevocationReason.CODE_REPLAY.name());
    }

    @Test
    @DisplayName("OAP-13: two refreshes of one refresh token that meet on its row end with one new token, and the second revokes the family as a reuse")
    void refreshTokenUsedTwiceAtOnce(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        TokenOutcome.Issued issued = OAuthFlows.issued(s, REDIRECT, null);
        String refreshToken = Objects.requireNonNull(issued.refreshToken());
        String clientId = tokens(s).authenticateAccessToken(issued.accessToken(), POLICY).orElseThrow().clientId();
        String familyId = familyOf(s, issued.accessToken());
        HeldTransaction<Integer> tokenRow = HeldTransaction.start(s.ctx(), () -> s.ctx().jdbc()
                .sql("SELECT token_hash FROM oauth_refresh_token WHERE token_hash = :hash FOR UPDATE")
                .param("hash", Sha256.ofText(refreshToken).hex()).query(String.class).list().size());
        int holder = tokenRow.awaitHeld();
        Future<TokenOutcome> first = Parallel.start(() -> OAuthFlows.refresh(s, clientId, refreshToken,
                null));
        Future<TokenOutcome> second = Parallel.start(() -> OAuthFlows.refresh(s, clientId, refreshToken,
                null));
        // both refreshes wait on the held row: one for the holder, the other for the holder or behind the first
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10))
                .until(() -> first.isDone() || second.isDone() || s.ctx().jdbc().sql("""
                        SELECT COUNT(*) FROM pg_stat_activity a WHERE a.wait_event_type = 'Lock'
                        AND (:holder = ANY (pg_blocking_pids(a.pid)) OR EXISTS (SELECT 1 FROM pg_stat_activity b
                        WHERE :holder = ANY (pg_blocking_pids(b.pid)) AND b.pid = ANY (pg_blocking_pids(a.pid))))
                        """).param("holder", holder).query(Long.class).single() >= 2);
        tokenRow.release();

        List<TokenOutcome> outcomes = List.of(outcome(first), outcome(second));
        assertThat(outcomes).containsOnlyOnce(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(outcomes).filteredOn(TokenOutcome.Issued.class::isInstance).hasSize(1);
        assertThat(family(s, familyId).revocationReason()).isEqualTo(OAuthRevocationReason.REUSE_DETECTED);
    }

    @Test
    @DisplayName("OAP-13: a refresh whose family is revoked while it waits for the family row is invalid_grant")
    void familyRevokedDuringRefresh(Scenario s, @TempDir Path keys) throws Exception {
        OAuthFlows.installKey(s, keys);
        TokenOutcome.Issued issued = OAuthFlows.issued(s, REDIRECT, null);
        String refreshToken = Objects.requireNonNull(issued.refreshToken());
        String clientId = tokens(s).authenticateAccessToken(issued.accessToken(), POLICY).orElseThrow().clientId();
        String familyId = familyOf(s, issued.accessToken());
        Instant now = s.bean(TestClock.class).instant();
        HeldTransaction<Boolean> revoking = HeldTransaction.start(s.ctx(), () -> s.bean(OAuthTokenRepository.class)
                .revokeFamily(familyId, now, "test", OAuthRevocationReason.CLIENT_REVOKED));
        int holder = revoking.awaitHeld();
        Future<TokenOutcome> refresh = Parallel.start(() -> OAuthFlows.refresh(s, clientId, refreshToken,
                null));
        waiterForHolder(s, holder);
        revoking.release();

        assertThat(outcome(refresh)).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(family(s, familyId).revocationReason()).isEqualTo(OAuthRevocationReason.CLIENT_REVOKED);
    }

    @Test
    @DisplayName("OAP-13: a family stored as revoked keeps its revocation, and a pruning with no batch removes nothing")
    void storedRevocationAndEmptyPruning(Scenario s) {
        String clientId = OAuthFlows.publicClient(s, REDIRECT);
        OAuthTokenRepository families = s.bean(OAuthTokenRepository.class);
        Instant longAgo = Instant.parse("2001-01-01T00:00:00Z");
        String familyId = UUID.randomUUID().toString();
        families.insertFamily(new OAuthTokenFamily(familyId, clientId, AuthorId.of("oauth:stored-revoked"),
                OAuthFlows.RESOURCE_URI, "mcp:tools", OAuthFlows.OWNER.value(), longAgo, longAgo,
                longAgo.plus(Duration.ofDays(1)), longAgo, "test", OAuthRevocationReason.TOKEN_REVOKED));

        assertThat(family(s, familyId).revocationReason()).isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
        assertThat(families.pruneExpiredAndRevoked(Instant.parse("2030-01-01T00:00:00Z"), 0))
                .isEqualTo(new OAuthTokenRepository.PruneResult(0, 0));
        assertThat(families.findFamily(familyId)).isPresent();
    }

    private static int waiterForHolder(Scenario s, int holder) {
        LockWaits.awaitWaitingFor(s.ctx().jdbc(), holder);
        return s.ctx().jdbc().sql("SELECT pid FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                + "AND :holder = ANY (pg_blocking_pids(pid))").param("holder", holder).query(Integer.class).single();
    }
}
