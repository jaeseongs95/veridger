// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceAccessMode;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.veridger.adapter.junit5.VeridgerCase;
import org.veridger.adapter.junit5.VeridgerKind;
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
import org.veridger.application.support.LedgerAppContext;
import org.veridger.application.support.LedgerServiceTest;
import org.veridger.application.support.TestClock;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.testplatform.database.StoredRows;

/**
 * OAP-13: the token endpoint, the revocation endpoint and the access-token check refuse each malformed or foreign input
 * with the error RFC 6749, RFC 7009 and RFC 6750 name for it, and authenticate a confidential client by exactly one method.
 * Two requests that race on one code or one refresh token are in {@link OAuthConcurrentUseTest}.
 */
@VeridgerKind("INT")
@LedgerServiceTest
class OAuthTokenEndpointEdgeTest {

    private static final String REDIRECT = "https://client.example.test/cb";
    private static final TokenPolicy POLICY = OAuthFlows.POLICY;
    private static final Duration ACCESS = POLICY.accessTokenTtl();

    private static OAuthTokenService tokens(LedgerAppContext ctx) {
        return ctx.bean(OAuthTokenService.class);
    }

    private static RegisteredClient confidential(LedgerAppContext ctx, OAuthClientAuthMethod method) {
        return ctx.bean(OAuthAdminService.class).registerManualClient(new ManualClientCommand(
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

    private static OAuthTokenFamily family(LedgerAppContext ctx, String familyId) {
        return ctx.bean(OAuthTokenRepository.class).findFamily(familyId).orElseThrow();
    }

    private static String familyOf(LedgerAppContext ctx, String accessToken) {
        return tokens(ctx).authenticateAccessToken(accessToken, POLICY).orElseThrow().familyId();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8454")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OAP-13: a token or revocation request without its required parts is invalid_request, an unknown grant type unsupported_grant_type, and missing credentials invalid_client")
    void malformedRequests(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        String clientId = OAuthFlows.publicClient(ctx, REDIRECT);
        ClientCredentials client = publicCredentials(clientId);
        OAuthTokenService service = tokens(ctx);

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

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8455")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OAP-13: a confidential client authenticates by exactly one method with its secret; two methods, a malformed Basic header, another id in the form, a wrong method or secret, and a revoked client are refused")
    void clientAuthentication(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        RegisteredClient basicClient = confidential(ctx, OAuthClientAuthMethod.CLIENT_SECRET_BASIC);
        RegisteredClient postClient = confidential(ctx, OAuthClientAuthMethod.CLIENT_SECRET_POST);
        String basicId = basicClient.client().clientId();
        String postId = postClient.client().clientId();
        OAuthTokenService service = tokens(ctx);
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

        ctx.bean(OAuthAdminService.class).revokeClient(basicId, OAuthFlows.OWNER);
        assertThat(service.exchange(refreshRequest("unknown", null, null,
                new ClientCredentials(header, null, null))))
                .as("a revoked client").isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT));
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8456")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OAP-13: a code or refresh exchange for another resource is invalid_target, for a scope it was not granted invalid_scope, and a refresh of an expired family or of another client invalid_grant")
    void targetsScopesAndFamilies(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        String clientId = OAuthFlows.publicClient(ctx, REDIRECT);
        ClientCredentials client = publicCredentials(clientId);
        OAuthTokenService service = tokens(ctx);
        TokenPolicy otherServer = TokenPolicy.of(OAuthFlows.ISSUER, "https://other.example.test/mcp",
                POLICY.accessTokenTtl(), POLICY.refreshTokenTtl());

        String code = OAuthFlows.approvedCode(ctx, OAuthFlows.query(clientId, REDIRECT, null));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT,
                "https://other.example.test/mcp", null, client, POLICY)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, "not a uri", null, client,
                POLICY))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, null, null, client,
                otherServer))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, null, null, client,
                TokenPolicy.of(OAuthFlows.ISSUER, "not a uri", POLICY.accessTokenTtl(), POLICY.refreshTokenTtl()))))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, null, "mcp:admin", client,
                POLICY))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_SCOPE));
        assertThat(service.exchange(codeRequest(code, OAuthFlows.VERIFIER, REDIRECT, "\t", null, client, POLICY)))
                .as("a control character is not an omitted resource")
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        TokenOutcome.Issued issued = (TokenOutcome.Issued) service.exchange(codeRequest(code, OAuthFlows.VERIFIER,
                REDIRECT, " ", null, client, POLICY));
        assertThat(issued.refreshToken()).isNotNull();
        String refreshToken = Objects.requireNonNull(issued.refreshToken());
        String familyId = familyOf(ctx, issued.accessToken());

        assertThat(service.exchange(refreshRequest(refreshToken, "https://other.example.test/mcp", null,
                client))).isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_TARGET));
        assertThat(service.exchange(refreshRequest(refreshToken, null, "mcp:admin", client)))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_SCOPE));
        String otherClient = OAuthFlows.publicClient(ctx, REDIRECT);
        assertThat(service.exchange(refreshRequest(refreshToken, null, null, publicCredentials(otherClient))))
                .isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));

        TestClock clock = ctx.bean(TestClock.class);
        String late = OAuthFlows.approvedCode(ctx, OAuthFlows.query(clientId, REDIRECT, null));
        clock.set(clock.instant().plus(OAuthConsentService.AUTH_CODE_TTL).plusSeconds(1));
        assertThat(service.exchange(codeRequest(late, OAuthFlows.VERIFIER, REDIRECT, null, null, client, POLICY)))
                .as("an expired code").isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        clock.set(clock.instant().plus(POLICY.refreshTokenTtl()).plusSeconds(1));
        assertThat(service.exchange(refreshRequest(refreshToken, null, null, client)))
                .as("the family expired").isEqualTo(new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT));
        assertThat(family(ctx, familyId).revokedAt()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8457")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OAP-13: revocation revokes a refresh token or an access token of the calling client only; a foreign, unknown or unverifiable token is answered with success and changes nothing")
    void revocation(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        OAuthTokenService service = tokens(ctx);
        TokenOutcome.Issued first = OAuthFlows.issued(ctx, REDIRECT, null);
        String firstClient = tokens(ctx).authenticateAccessToken(first.accessToken(), POLICY).orElseThrow().clientId();
        TokenOutcome.Issued second = OAuthFlows.issued(ctx, REDIRECT, null);
        String secondClient = tokens(ctx).authenticateAccessToken(second.accessToken(), POLICY).orElseThrow().clientId();
        String firstFamily = familyOf(ctx, first.accessToken());
        String secondFamily = familyOf(ctx, second.accessToken());
        TokenPolicy unusableResource = TokenPolicy.of(OAuthFlows.ISSUER, "not a uri", POLICY.accessTokenTtl(),
                POLICY.refreshTokenTtl());

        for (RevokeRequest foreign : List.of(
                new RevokeRequest(second.refreshToken(), null, publicCredentials(firstClient), POLICY),
                new RevokeRequest(second.accessToken(), null, publicCredentials(firstClient), POLICY),
                new RevokeRequest("not-a-token", null, publicCredentials(firstClient), POLICY),
                new RevokeRequest(second.accessToken(), null, publicCredentials(secondClient), unusableResource))) {
            assertThat(service.revoke(foreign)).isEqualTo(new RevokeOutcome.Succeeded());
        }
        assertThat(family(ctx, secondFamily).revokedAt()).isNull();
        assertThat(family(ctx, firstFamily).revokedAt()).isNull();

        assertThat(service.revoke(new RevokeRequest(" " + second.accessToken() + " ", "access_token",
                publicCredentials(secondClient), POLICY))).isEqualTo(new RevokeOutcome.Succeeded());
        assertThat(family(ctx, secondFamily).revocationReason()).isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
        assertThat(family(ctx, firstFamily).revokedAt()).isNull();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8458")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ)
    @Test
    @DisplayName("OAP-13: an access token is refused when it is blank, when the resource is unusable, when its family is unknown, revoked, of another client or of another author, and when its client is revoked; the family check answers the same")
    void accessTokenChecks(LedgerAppContext ctx, @TempDir Path keys) {
        OAuthFlows.installKey(ctx, keys);
        OAuthTokenService service = tokens(ctx);
        TokenOutcome.Issued issued = OAuthFlows.issued(ctx, REDIRECT, null);
        OAuthTokenService.AuthenticatedOAuthCaller caller = service.authenticateAccessToken(issued.accessToken(),
                POLICY).orElseThrow();
        OAuthAccessTokenCodec codec = ctx.bean(OAuthAccessTokenCodec.class);
        Instant now = ctx.bean(TestClock.class).instant();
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

        TokenOutcome.Issued other = OAuthFlows.issued(ctx, REDIRECT, null);
        String otherFamily = familyOf(ctx, other.accessToken());
        ctx.txVoid(() -> ctx.bean(OAuthTokenRepository.class).revokeFamily(otherFamily, now, "test", OAuthRevocationReason.TOKEN_REVOKED));
        assertThat(service.isFamilyLive(otherFamily, ACCESS)).isFalse();
        assertThat(service.authenticateAccessToken(other.accessToken(), POLICY)).isEmpty();

        ctx.bean(OAuthAdminService.class).revokeClient(caller.clientId(), OAuthFlows.OWNER);
        ctx.jdbc().sql("UPDATE oauth_token_family SET revoked_at = NULL, revoked_by = NULL, "
                + "revocation_reason = NULL WHERE family_id = :id").param("id", caller.familyId()).update();
        assertThat(service.authenticateAccessToken(issued.accessToken(), POLICY)).as("a revoked client").isEmpty();
        assertThat(service.isFamilyLive(caller.familyId(), ACCESS)).as("a live family of a revoked client").isFalse();
    }

    @VeridgerCase("PG_LEDGER_MCP-TC-INT-8462")
    @ResourceLock(value = StoredRows.OAUTH, mode = ResourceAccessMode.READ_WRITE)
    @Test
    @DisplayName("OAP-13: a family stored as revoked keeps its revocation, and a pruning with no batch removes nothing")
    void storedRevocationAndEmptyPruning(LedgerAppContext ctx) {
        String clientId = OAuthFlows.publicClient(ctx, REDIRECT);
        OAuthTokenRepository families = ctx.bean(OAuthTokenRepository.class);
        Instant longAgo = Instant.parse("2001-01-01T00:00:00Z");
        String familyId = UUID.randomUUID().toString();
        ctx.txVoid(() -> families.insertFamily(new OAuthTokenFamily(familyId, clientId, AuthorId.of("oauth:stored-revoked"),
                OAuthFlows.RESOURCE_URI, "mcp:tools", OAuthFlows.OWNER.value(), longAgo, longAgo,
                longAgo.plus(Duration.ofDays(1)), longAgo, "test", OAuthRevocationReason.TOKEN_REVOKED)));

        try {
            assertThat(family(ctx, familyId).revocationReason()).isEqualTo(OAuthRevocationReason.TOKEN_REVOKED);
            assertThat(ctx.tx(() -> families.pruneExpiredAndRevoked(Instant.parse("2030-01-01T00:00:00Z"), 0)))
                    .isEqualTo(new OAuthTokenRepository.PruneResult(0, 0));
            assertThat(families.findFamily(familyId)).isPresent();
        } finally {
            // a family of 2001 that is left would be removed, and counted, by the pruning of another test
            ctx.tx(() -> families.pruneExpiredAndRevoked(longAgo.plus(Duration.ofDays(2)), 200));
        }
    }
}
