// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.oauth.OAuthAccessTokenCodec.AccessTokenClaims;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository.ClientRow;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthTokenRepository.FamilyOfLiveClient;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.domain.model.OAuthAuthCode;
import org.veridger.domain.model.OAuthRefreshToken;
import org.veridger.domain.model.OAuthTokenFamily;
import org.veridger.domain.rule.OAuthClientAuthMethod;
import org.veridger.domain.rule.OAuthGrantType;
import org.veridger.domain.rule.OAuthRevocationReason;
import org.veridger.domain.value.AuthorId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.VisibleText;

/**
 * OAuth 2.1 token endpoint ({@code authorization_code} + PKCE {@code S256}, {@code refresh_token} rotation with reuse
 * family revocation), RFC 7009 token revocation, and read-only transport access-token authentication.
 *
 * <p>Protocol failures return {@link TokenOutcome.Rejected} rather than throwing unchecked exceptions so security
 * state transitions (such as revoking an entire token family upon authorization-code replay or refresh-token reuse)
 * commit durably to the database.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class OAuthTokenService {

    private static final Pattern PKCE_VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    /** Constant-work dummy hash compared when a public or unknown client secret is checked. */
    private static final byte[] DUMMY_SECRET_HASH = Sha256.ofText("veridger-oauth-dummy-secret").hex()
            .getBytes(StandardCharsets.UTF_8);

    /** Client credentials extracted from HTTP Basic {@code Authorization} header and/or form parameters. */
    public record ClientCredentials(@Nullable String basicAuthorizationHeader, @Nullable String formClientId,
            @Nullable String formClientSecret) {
    }

    /** Server policy configuration passed into token issuance and verification calls. */
    public record TokenPolicy(String issuer, String expectedResourceUri, Duration accessTokenTtl,
            Duration refreshTokenTtl, Duration retiredKeyLifetime) {

        public static TokenPolicy of(String issuer, String expectedResourceUri, Duration accessTokenTtl,
                Duration refreshTokenTtl) {
            return new TokenPolicy(issuer, expectedResourceUri, accessTokenTtl, refreshTokenTtl, accessTokenTtl);
        }
    }

    /** Parameters of {@code POST /oauth/token} ({@code authorization_code} or {@code refresh_token}). */
    public record TokenRequest(@Nullable String grantType, @Nullable String code, @Nullable String redirectUri,
            @Nullable String codeVerifier, @Nullable String refreshToken, @Nullable String resource,
            @Nullable String scope, @Nullable ClientCredentials credentials, @Nullable TokenPolicy policy) {
    }

    /** Parameters of {@code POST /oauth/revoke} (RFC 7009). */
    public record RevokeRequest(@Nullable String token, @Nullable String tokenTypeHint,
            @Nullable ClientCredentials credentials, @Nullable TokenPolicy policy) {
    }

    /** Result of {@code POST /oauth/token}. */
    public sealed interface TokenOutcome {
        record Issued(String accessToken, String tokenType, long expiresIn, @Nullable String refreshToken, String scope)
                implements TokenOutcome {
        }

        record Rejected(OAuthProtocolError error) implements TokenOutcome {
        }
    }

    /** Result of {@code POST /oauth/revoke}. */
    public sealed interface RevokeOutcome {
        record Succeeded() implements RevokeOutcome {
        }

        record Rejected(OAuthProtocolError error) implements RevokeOutcome {
        }
    }

    /** Result of the authentication of a client of {@code /oauth/token} and {@code /oauth/revoke}. */
    public sealed interface ClientOutcome {
        record Accepted(String clientId) implements ClientOutcome {
        }

        record Rejected(OAuthProtocolError error) implements ClientOutcome {
        }
    }

    /** Verified OAuth caller returned by {@link #authenticateAccessToken} for {@code /mcp} transport binding. */
    public record AuthenticatedOAuthCaller(AuthorId authorId, String clientId, String familyId, String grantedScopes) {
    }

    /** What the authentication of a client gives: the client, or the error the token endpoint answers. */
    private sealed interface ClientAuthResult {
    }

    private record Authenticated(ClientRow client) implements ClientAuthResult {
    }

    /** What a request gets of a grant: its resource and scopes, or the error the token endpoint answers. */
    private sealed interface NarrowingResult {
    }

    private record Narrowed(String audience, String scopes) implements NarrowingResult {
    }

    private record Failed(OAuthProtocolError error) implements ClientAuthResult, NarrowingResult {
    }

    private record BasicPair(String clientId, String clientSecret) {
    }

    private final OAuthClientRepository clients;
    private final OAuthAuthCodeRepository authCodes;
    private final OAuthTokenRepository tokens;
    private final OAuthAccessTokenCodec codec;
    private final Clock clock;
    @Qualifier(LedgerIdConfiguration.RANDOM)
    private final SecureRandom random;

    /**
     * Whether the credentials are those of a live client. {@link #exchange} and {@link #revoke} check them again in
     * their own transaction, so a client that was revoked in between gets nothing.
     */
    @Transactional(readOnly = true)
    public ClientOutcome authenticate(@Nullable ClientCredentials credentials) {
        ClientAuthResult auth = authenticateClient(credentials);
        if (auth instanceof Failed(OAuthProtocolError error)) {
            return new ClientOutcome.Rejected(error);
        }
        return new ClientOutcome.Accepted(((Authenticated) auth).client().clientId());
    }

    /** Handles both {@code authorization_code} and {@code refresh_token} grants on {@code POST /oauth/token}. */
    public TokenOutcome exchange(@Nullable TokenRequest request) {
        TokenPolicy policy = request == null ? null : request.policy();
        if (request == null || policy == null || request.grantType() == null || !VisibleText.hasVisibleGlyph(request.grantType())) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_REQUEST);
        }
        ClientAuthResult auth = authenticateClient(request.credentials());
        if (auth instanceof Failed(OAuthProtocolError error)) {
            return new TokenOutcome.Rejected(error);
        }
        ClientRow client = ((Authenticated) auth).client();

        Optional<OAuthGrantType> grantType = OAuthGrantType.fromWireValue(request.grantType());
        if (grantType.isEmpty()) {
            return new TokenOutcome.Rejected(OAuthProtocolError.UNSUPPORTED_GRANT_TYPE);
        }
        return switch (grantType.orElseThrow()) {
            case AUTHORIZATION_CODE -> exchangeAuthorizationCode(client, request, policy);
            case REFRESH_TOKEN -> exchangeRefreshToken(client, request, policy);
        };
    }

    /** Handles RFC 7009 token revocation ({@code POST /oauth/revoke}). */
    public RevokeOutcome revoke(@Nullable RevokeRequest request) {
        if (request == null || request.policy() == null || request.token() == null || !VisibleText.hasVisibleGlyph(request.token())) {
            return new RevokeOutcome.Rejected(OAuthProtocolError.INVALID_REQUEST);
        }
        ClientAuthResult auth = authenticateClient(request.credentials());
        if (auth instanceof Failed(OAuthProtocolError error)) {
            return new RevokeOutcome.Rejected(error);
        }
        ClientRow client = ((Authenticated) auth).client();
        String rawToken = VisibleText.stripEdges(request.token());
        Instant now = clock.instant();
        String actor = "client:" + client.clientId();

        String tokenHash = Sha256.ofText(rawToken).hex();
        Optional<OAuthRefreshToken> refreshRow = tokens.findRefreshToken(tokenHash);
        if (refreshRow.isPresent()) {
            Optional<OAuthTokenFamily> family = tokens.findFamily(refreshRow.orElseThrow().familyId());
            if (family.isPresent() && Objects.equals(client.clientId(), family.orElseThrow().clientId())) {
                tokens.revokeFamily(family.orElseThrow().familyId(), now, actor, OAuthRevocationReason.TOKEN_REVOKED);
                OAuthOperationsLog.familyRevoked(family.orElseThrow().familyId(), client.clientId(),
                        OAuthRevocationReason.TOKEN_REVOKED, actor);
            }
            return new RevokeOutcome.Succeeded();
        }

        Optional<String> expectedAudience = OAuthUriPolicy.canonicalHttpUri(request.policy().expectedResourceUri());
        if (expectedAudience.isPresent()) {
            Optional<AccessTokenClaims> claims = codec.verifyJwt(rawToken, request.policy().issuer(),
                    expectedAudience.orElseThrow(), now, request.policy().retiredKeyLifetime());
            if (claims.isPresent() && Objects.equals(client.clientId(), claims.orElseThrow().cid())) {
                tokens.revokeFamily(claims.orElseThrow().fam(), now, actor, OAuthRevocationReason.TOKEN_REVOKED);
                OAuthOperationsLog.familyRevoked(claims.orElseThrow().fam(), client.clientId(),
                        OAuthRevocationReason.TOKEN_REVOKED, actor);
            }
        }
        return new RevokeOutcome.Succeeded();
    }

    /**
     * Read-only verification of an EdDSA Bearer access token on {@code /mcp}: checks cryptographic signature,
     * {@code iss}, {@code aud}, {@code exp}, and performs a read-only database liveness check on both
     * {@code oauth_token_family} and {@code oauth_client} (zero row locks, immediate revocation enforcement for all
     * read and write MCP tools).
     */
    @Transactional(readOnly = true)
    public Optional<AuthenticatedOAuthCaller> authenticateAccessToken(@Nullable String rawJwt, String expectedIssuer,
            String expectedResourceUri) {
        return authenticateAccessToken(rawJwt, expectedIssuer, expectedResourceUri, Duration.ZERO);
    }

    /**
     * As {@link #authenticateAccessToken(String, String, String)} for the server's policy: a token signed by a key
     * that was retired less than the access-token lifetime ago, and issued before it was retired, is still accepted.
     */
    @Transactional(readOnly = true)
    public Optional<AuthenticatedOAuthCaller> authenticateAccessToken(@Nullable String rawJwt, TokenPolicy policy) {
        return authenticateAccessToken(rawJwt, policy.issuer(), policy.expectedResourceUri(),
                policy.retiredKeyLifetime());
    }

    private Optional<AuthenticatedOAuthCaller> authenticateAccessToken(@Nullable String rawJwt, String expectedIssuer,
            String expectedResourceUri, Duration retiredKeyLifetime) {
        if (!VisibleText.hasVisibleGlyph(rawJwt)) {
            return Optional.empty();
        }
        Optional<String> canonicalAudience = OAuthUriPolicy.canonicalHttpUri(expectedResourceUri);
        if (canonicalAudience.isEmpty()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        Optional<AccessTokenClaims> verified = codec.verifyJwt(rawJwt, expectedIssuer, canonicalAudience.orElseThrow(),
                now, retiredKeyLifetime);
        if (verified.isEmpty()) {
            return Optional.empty();
        }
        AccessTokenClaims claims = verified.orElseThrow();
        Optional<OAuthTokenFamily> familyOpt = tokens.findFamily(claims.fam());
        if (familyOpt.isEmpty()) {
            return Optional.empty();
        }
        OAuthTokenFamily family = familyOpt.orElseThrow();
        if (!family.isLiveAt(now)
                || !Objects.equals(claims.cid(), family.clientId())
                || !Objects.equals(claims.sub(), family.authorId().value())) {
            return Optional.empty();
        }
        Optional<ClientRow> clientOpt = clients.findByClientId(claims.cid());
        if (clientOpt.isEmpty() || clientOpt.orElseThrow().revokedAt() != null) {
            return Optional.empty();
        }
        return Optional.of(new AuthenticatedOAuthCaller(family.authorId(), claims.cid(), claims.fam(), claims.scope()));
    }

    /**
     * Whether a token family can still authorize a caller now: {@link #liveFamilies} for one family. A blank or missing
     * id is not live.
     */
    @Transactional(readOnly = true)
    public boolean isFamilyLive(@Nullable String familyId, Duration accessTokenTtl) {
        return VisibleText.hasVisibleGlyph(familyId) && !liveFamilies(List.of(familyId), accessTokenTtl).isEmpty();
    }

    /**
     * Those of the token families that can still authorize a caller now: the family exists, is not revoked, the
     * connection can still authenticate ({@link OAuthTokenFamily#isLiveAt(Instant, boolean, Duration)}: until its
     * expiry with an unused refresh token, else until the last access token issued for it expires), and its client is
     * not revoked. A read without row locks, for streams that were authenticated when they opened; however many
     * families are asked, it takes one statement per chunk of the ids.
     */
    @Transactional(readOnly = true)
    public Set<String> liveFamilies(Collection<String> familyIds, Duration accessTokenTtl) {
        List<FamilyOfLiveClient> found = tokens.findFamiliesOfLiveClients(
                familyIds.stream().filter(VisibleText::hasVisibleGlyph).toList());
        Instant now = clock.instant();
        return found.stream()
                .filter(row -> row.family().isLiveAt(now, row.refreshable(), accessTokenTtl))
                .map(row -> row.family().familyId())
                .collect(Collectors.toUnmodifiableSet());
    }

    private TokenOutcome exchangeAuthorizationCode(ClientRow client, TokenRequest request, TokenPolicy policy) {
        if (request.code() == null || !VisibleText.hasVisibleGlyph(request.code())
                || request.codeVerifier() == null || !PKCE_VERIFIER.matcher(request.codeVerifier()).matches()
                || request.redirectUri() == null || !VisibleText.hasVisibleGlyph(request.redirectUri())) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_REQUEST);
        }
        Instant now = clock.instant();
        String codeHash = Sha256.ofText(VisibleText.stripEdges(request.code())).hex();
        Optional<OAuthAuthCode> found = authCodes.findByCodeHash(codeHash);
        if (found.isEmpty()) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }
        OAuthAuthCode authCode = found.orElseThrow();
        boolean ownCode = Objects.equals(client.clientId(), authCode.clientId());
        boolean verifierMatches = pkceMatches(authCode, request.codeVerifier());
        if (authCode.consumedAt() != null) {
            // RFC 6749 section 4.1.2: the tokens of a code used twice are revoked, but only on a replay by the client
            // the code was issued to (authenticated above) that also proves the PKCE verifier bound to the code; a
            // replay by any other caller is refused and changes nothing
            if (authCode.familyId() != null && ownCode && verifierMatches) {
                tokens.revokeFamily(authCode.familyId(), now, "oauth:code-replay", OAuthRevocationReason.CODE_REPLAY);
                OAuthOperationsLog.codeReplayed(client.clientId(), authCode.familyId());
            }
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }
        if (!ownCode || !Objects.equals(request.redirectUri(), authCode.redirectUri())
                || !authCode.expiresAt().isAfter(now) || !verifierMatches) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }

        NarrowingResult narrowing = narrow(request, policy, authCode.resourceUri(), authCode.grantedScopes());
        if (narrowing instanceof Failed(OAuthProtocolError error)) {
            return new TokenOutcome.Rejected(error);
        }
        Narrowed narrowed = (Narrowed) narrowing;

        // the client row first, then the code: a revocation of the client (which locks the client row and then its
        // families) either waits for this exchange and revokes the family it makes, or commits first and this
        // exchange finds the client revoked and leaves the code unused
        if (!clients.lockLive(client.clientId())) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_CLIENT);
        }
        String familyId = UUID.randomUUID().toString();
        if (!authCodes.consumeCode(authCode.id(), codeHash, familyId, now)) {
            OAuthAuthCode latest = authCodes.findByCodeHash(codeHash).orElse(authCode);
            if (latest.familyId() != null) {
                tokens.revokeFamily(latest.familyId(), now, "oauth:code-replay", OAuthRevocationReason.CODE_REPLAY);
                OAuthOperationsLog.codeReplayed(client.clientId(), latest.familyId());
            }
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }

        Instant accessExpiresAt = now.plus(policy.accessTokenTtl());
        // the connection lasts as long as it can authenticate: with a refresh token for the refresh-token lifetime,
        // without one only as long as the access token issued here
        Instant familyExpiresAt = grantsRefresh(narrowed.scopes())
                ? now.plus(policy.refreshTokenTtl()) : accessExpiresAt;
        OAuthTokenFamily family = new OAuthTokenFamily(
                familyId,
                client.clientId(),
                authCode.authorId(),
                narrowed.audience(),
                narrowed.scopes(),
                authCode.ownerIdentity(),
                now,
                now,
                familyExpiresAt,
                null,
                null,
                null);
        tokens.insertFamily(family);

        String rawRefresh = issueRefreshToken(familyId, narrowed.scopes(), now);

        String accessJwt = codec.mint(
                policy.issuer(),
                narrowed.audience(),
                authCode.authorId(),
                client.clientId(),
                familyId,
                narrowed.scopes(),
                now,
                accessExpiresAt);

        OAuthOperationsLog.familyIssued(familyId, client.clientId(), authCode.authorId().value(),
                narrowed.scopes());
        return new TokenOutcome.Issued(
                accessJwt,
                "Bearer",
                policy.accessTokenTtl().toSeconds(),
                rawRefresh,
                narrowed.scopes());
    }

    private TokenOutcome exchangeRefreshToken(ClientRow client, TokenRequest request, TokenPolicy policy) {
        if (request.refreshToken() == null || !VisibleText.hasVisibleGlyph(request.refreshToken())) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_REQUEST);
        }
        Instant now = clock.instant();
        String oldRefreshHash = Sha256.ofText(VisibleText.stripEdges(request.refreshToken())).hex();
        Optional<OAuthRefreshToken> tokenOpt = tokens.findRefreshToken(oldRefreshHash);
        if (tokenOpt.isEmpty()) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }
        OAuthRefreshToken refreshRow = tokenOpt.orElseThrow();
        Optional<OAuthTokenFamily> familyOpt = tokens.findFamily(refreshRow.familyId());
        if (familyOpt.isEmpty()) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }
        OAuthTokenFamily family = familyOpt.orElseThrow();
        if (!Objects.equals(client.clientId(), family.clientId())) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }
        if (!refreshRow.isUnrotated()) {
            tokens.revokeFamily(family.familyId(), now, "oauth:reuse-guard", OAuthRevocationReason.REUSE_DETECTED);
            OAuthOperationsLog.refreshTokenReused(client.clientId(), family.familyId());
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }
        if (!family.isLiveAt(now)) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }

        NarrowingResult narrowing = narrow(request, policy, family.resourceUri(), family.grantedScopes());
        if (narrowing instanceof Failed(OAuthProtocolError error)) {
            return new TokenOutcome.Rejected(error);
        }
        Narrowed narrowed = (Narrowed) narrowing;

        if (!tokens.lockLiveFamily(family.familyId(), now)) {
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }
        if (!tokens.markRefreshTokenRotated(oldRefreshHash, now)) {
            tokens.revokeFamily(family.familyId(), now, "oauth:reuse-guard", OAuthRevocationReason.REUSE_DETECTED);
            OAuthOperationsLog.refreshTokenReused(client.clientId(), family.familyId());
            return new TokenOutcome.Rejected(OAuthProtocolError.INVALID_GRANT);
        }
        tokens.touchRefreshedFamily(family.familyId(), now);

        String nextRawRefresh = issueRefreshToken(family.familyId(), narrowed.scopes(), now);

        Instant accessExpiresAt = now.plus(policy.accessTokenTtl());
        if (nextRawRefresh == null) {
            // the presented refresh token was the last one: the connection ends with the access token issued here
            tokens.capFamilyExpiry(family.familyId(), accessExpiresAt);
        }
        String accessJwt = codec.mint(
                policy.issuer(),
                narrowed.audience(),
                family.authorId(),
                client.clientId(),
                family.familyId(),
                narrowed.scopes(),
                now,
                accessExpiresAt);

        OAuthOperationsLog.familyRefreshed(family.familyId(), client.clientId());
        return new TokenOutcome.Issued(
                accessJwt,
                "Bearer",
                policy.accessTokenTtl().toSeconds(),
                nextRawRefresh,
                narrowed.scopes());
    }

    /**
     * Stores and answers a new refresh token of the family when the granted scopes hold {@code offline_access}, and
     * answers {@code null} (no refresh token in the response) when they do not: a refresh token is the offline access
     * that the scope names, so a client that did not ask for it, or narrowed it away, gets none.
     */
    private @Nullable String issueRefreshToken(String familyId, String grantedScopes, Instant now) {
        if (!grantsRefresh(grantedScopes)) {
            return null;
        }
        String rawRefresh = randomUrlToken();
        tokens.insertRefreshToken(new OAuthRefreshToken(Sha256.ofText(rawRefresh).hex(), familyId, now, null));
        return rawRefresh;
    }

    /** Whether the granted scopes hold {@code offline_access}, the scope that a refresh token stands for. */
    private static boolean grantsRefresh(String grantedScopes) {
        return OAuthUriPolicy.containsScope(grantedScopes, OAuthUriPolicy.SCOPE_OFFLINE_ACCESS);
    }

    private ClientAuthResult authenticateClient(@Nullable ClientCredentials credentials) {
        if (credentials == null) {
            return new Failed(OAuthProtocolError.INVALID_CLIENT);
        }
        boolean hasBasic = credentials.basicAuthorizationHeader() != null
                && VisibleText.hasVisibleGlyph(credentials.basicAuthorizationHeader());
        boolean hasFormSecret = credentials.formClientSecret() != null && VisibleText.hasVisibleGlyph(credentials.formClientSecret());
        // RFC 6749 section 2.3: clients MUST NOT use more than one authentication mechanism in each request
        if (hasBasic && hasFormSecret) {
            return new Failed(OAuthProtocolError.INVALID_REQUEST);
        }

        String resolvedClientId;
        String presentedSecret = null;
        OAuthClientAuthMethod presentedMethod;

        if (hasBasic) {
            Optional<BasicPair> basic = parseBasicHeader(credentials.basicAuthorizationHeader());
            if (basic.isEmpty()) {
                return new Failed(OAuthProtocolError.INVALID_CLIENT);
            }
            BasicPair pair = basic.orElseThrow();
            if (credentials.formClientId() != null && VisibleText.hasVisibleGlyph(credentials.formClientId())
                    && !Objects.equals(pair.clientId(), VisibleText.stripEdges(credentials.formClientId()))) {
                return new Failed(OAuthProtocolError.INVALID_REQUEST);
            }
            resolvedClientId = pair.clientId();
            presentedSecret = pair.clientSecret();
            presentedMethod = OAuthClientAuthMethod.CLIENT_SECRET_BASIC;
        } else {
            if (credentials.formClientId() == null || !VisibleText.hasVisibleGlyph(credentials.formClientId())) {
                return new Failed(OAuthProtocolError.INVALID_CLIENT);
            }
            resolvedClientId = VisibleText.stripEdges(credentials.formClientId());
            if (hasFormSecret) {
                presentedSecret = credentials.formClientSecret();
                presentedMethod = OAuthClientAuthMethod.CLIENT_SECRET_POST;
            } else {
                presentedMethod = OAuthClientAuthMethod.NONE;
            }
        }

        OAuthClientAuthMethod method = presentedMethod;
        Optional<ClientRow> known = clients.findByClientId(resolvedClientId)
                .filter(row -> row.revokedAt() == null)
                .filter(row -> row.authMethod() == method);
        if (known.isPresent() && known.orElseThrow().authMethod() == OAuthClientAuthMethod.NONE) {
            return new Authenticated(known.orElseThrow());
        }
        // an unknown, revoked or mismatched client is compared with a dummy hash, so it takes as long as a wrong secret
        byte[] expectedHash = known.map(row -> utf8(row.secretHash())).orElse(DUMMY_SECRET_HASH);
        byte[] actualHash = utf8(Sha256.ofText(String.valueOf(presentedSecret)).hex());
        boolean secretMatches = MessageDigest.isEqual(expectedHash, actualHash);
        if (known.isPresent() && secretMatches) {
            return new Authenticated(known.orElseThrow());
        }
        return new Failed(OAuthProtocolError.INVALID_CLIENT);
    }

    private static Optional<BasicPair> parseBasicHeader(String header) {
        String trimmed = VisibleText.stripEdges(header);
        if (trimmed.length() < 7 || !trimmed.regionMatches(true, 0, "Basic ", 0, 6)) {
            return Optional.empty();
        }
        byte[] decodedBytes;
        try {
            decodedBytes = Base64.getDecoder().decode(VisibleText.stripEdges(trimmed.substring(6)));
        } catch (IllegalArgumentException badBase64) {
            return Optional.empty();
        }
        String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(decodedBytes))
                    .toString();
        } catch (CharacterCodingException badUtf8) {
            return Optional.empty();
        }
        int colon = decoded.indexOf(':');
        if (colon <= 0 || colon == decoded.length() - 1) {
            return Optional.empty();
        }
        Optional<String> rawId = urlDecodeFormComponent(decoded.substring(0, colon));
        Optional<String> rawSecret = urlDecodeFormComponent(decoded.substring(colon + 1));
        if (rawId.isEmpty() || rawSecret.isEmpty() || rawId.orElseThrow().isEmpty()
                || rawSecret.orElseThrow().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new BasicPair(rawId.orElseThrow(), rawSecret.orElseThrow()));
    }

    /** RFC 6749 section 2.3.1: client_id and client_secret in HTTP Basic use application/x-www-form-urlencoded encoding. */
    private static Optional<String> urlDecodeFormComponent(String encoded) {
        try {
            return Optional.of(URLDecoder.decode(encoded, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException malformedPercent) {
            return Optional.empty();
        }
    }

    /** The resource and the scopes the request asks for, which may not go beyond those of its grant. */
    private static NarrowingResult narrow(TokenRequest request, TokenPolicy policy, String boundResource,
            String grantedScopes) {
        Optional<String> audience = resolveTargetAudience(request.resource(), boundResource, policy.expectedResourceUri());
        if (audience.isEmpty()) {
            return new Failed(OAuthProtocolError.INVALID_TARGET);
        }
        Optional<String> scopes = OAuthUriPolicy.narrowScopes(request.scope(), grantedScopes);
        if (scopes.isEmpty()) {
            return new Failed(OAuthProtocolError.INVALID_SCOPE);
        }
        return new Narrowed(audience.orElseThrow(), scopes.orElseThrow());
    }

    private static Optional<String> resolveTargetAudience(@Nullable String requestedResource, String boundResource,
            String serverResourceUri) {
        Optional<String> canonicalServer = OAuthUriPolicy.canonicalHttpUri(serverResourceUri);
        if (canonicalServer.isEmpty() || !Objects.equals(canonicalServer.orElseThrow(), boundResource)) {
            return Optional.empty();
        }
        // only a blank value without a control character counts as omitted: a tab alone names no resource
        if (VisibleText.token(requestedResource).isEmpty()) {
            return Optional.of(boundResource);
        }
        Optional<String> canonicalRequested = OAuthUriPolicy.canonicalHttpUri(requestedResource);
        if (canonicalRequested.isEmpty() || !Objects.equals(boundResource, canonicalRequested.orElseThrow())) {
            return Optional.empty();
        }
        return Optional.of(boundResource);
    }

    /** Whether the PKCE {@code S256} challenge of the code is that of the verifier, compared in constant time. */
    private static boolean pkceMatches(OAuthAuthCode authCode, String codeVerifier) {
        return MessageDigest.isEqual(utf8(authCode.codeChallenge()), utf8(pkceS256(codeVerifier)));
    }

    private static String pkceS256(String codeVerifier) {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-256")
                    .digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
            return URL_ENCODER.encodeToString(sha);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Missing SHA-256", impossible);
        }
    }

    private static byte[] utf8(@Nullable String text) {
        return text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
    }

    private String randomUrlToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }
}
