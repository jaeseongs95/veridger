// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.veridger.application.LedgerIdConfiguration;
import org.veridger.application.ci.CiOidcExchangeSteps.Commit;
import org.veridger.application.ci.OidcJwtVerifier.ParsedJwt;
import org.veridger.application.ci.OidcJwtVerifier.VerifiedToken;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;
import org.veridger.domain.value.VisibleText;

/**
 * Exchanges verified vendor-neutral OIDC JWTs for short-lived database-verified CI credentials ({@code vdc_}).
 * Enforces a per-policy limit of 60 issued exchanges per minute (never IP-based; a token that no policy verifies, a token
 * whose {@code jti} was already used, and an exchange that failed are not counted, and a token presented many times at once
 * counts once), {@code jti} replay prevention, and a 15-minute default / 1-hour maximum lifetime. The limits of at most
 * {@value #MAX_TRACKED_POLICIES} policies are tracked: when that many
 * policies issued an exchange in the last minute, another policy waits for the next minute.
 *
 * <p>Opens no transaction of its own so remote OIDC discovery and JWKS HTTP I/O run strictly outside database
 * transactions; each short database step delegates to {@link CiOidcExchangeSteps}.
 */
@Component
public class CiOidcExchangeService {

    public static final int DEFAULT_TTL_SECONDS = 900;
    public static final int MIN_TTL_SECONDS = 60;
    public static final int MAX_TTL_SECONDS = 3600;
    public static final int RATE_LIMIT_PER_MINUTE = 60;
    static final int MAX_TRACKED_POLICIES = 1024;
    private static final int TOKEN_RANDOM_BYTES = 32;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    /** Exchange response containing the one-time short-lived {@code vdc_} token and granted CI scopes. */
    public record ExchangeResult(String accessToken, Instant expiresAt, int expiresInSeconds, String projectId,
            String trustId, List<String> scopes) {
    }

    private final CiOidcExchangeSteps steps;
    private final OidcJwtVerifier verifier;
    private final Clock clock;
    private final SecureRandom random;
    private final ExchangeRateLimiter limiter;

    CiOidcExchangeService(CiOidcExchangeSteps steps, OidcJwtVerifier verifier, Clock clock,
            @Qualifier(LedgerIdConfiguration.RANDOM) SecureRandom random) {
        this.steps = steps;
        this.verifier = verifier;
        this.clock = clock;
        this.random = random;
        this.limiter = new ExchangeRateLimiter(clock, RATE_LIMIT_PER_MINUTE, MAX_TRACKED_POLICIES);
    }

    /**
     * Verifies {@code rawOidcJwt} against active OIDC trust policies of {@code projectId}, consumes its {@code jti}
     * digest, and issues a short-lived {@code vdc_} credential persisted in {@code test_ci_exchange}. A policy that was
     * changed or is no longer active when the exchange is stored is passed over like one that does not verify the token.
     */
    public ExchangeResult exchange(@Nullable String projectId, @Nullable String rawOidcJwt,
            @Nullable Integer requestedTtlSeconds) {
        if (!VisibleText.hasVisibleGlyph(projectId)) {
            throw rejected();
        }
        String normalizedProject = ProjectId.of(VisibleText.token(projectId)).value();
        Optional<ParsedJwt> parsedOpt = verifier.parseStructure(rawOidcJwt);
        if (parsedOpt.isEmpty()) {
            throw rejected();
        }
        ParsedJwt parsed = parsedOpt.orElseThrow();
        String issuer = parsed.issuer();
        if (issuer == null || !VisibleText.hasVisibleGlyph(issuer)) {
            throw rejected();
        }
        List<OidcTrustPolicy> candidates = steps.activePolicies(normalizedProject, issuer);
        if (candidates.isEmpty()) {
            throw rejected();
        }
        for (OidcTrustPolicy policy : candidates) {
            Optional<VerifiedToken> verifiedOpt = verifier.verifyAgainst(parsed, policy);
            if (verifiedOpt.isEmpty()) {
                continue;
            }
            Optional<ExchangeResult> issued = issue(policy, verifiedOpt.orElseThrow(), clampTtl(requestedTtlSeconds));
            if (issued.isPresent()) {
                return issued.orElseThrow();
            }
        }
        throw rejected();
    }

    /**
     * Stores the exchange of a verified token under the policy; empty when the policy is not the active one any more that
     * verified it. A place in the limit is taken only here, once the policy verified the token, and is given back unless the
     * exchange was stored: neither a forged token, nor the replay of a leaked one, nor a failure of the database uses up the
     * limit of the policy.
     */
    private Optional<ExchangeResult> issue(OidcTrustPolicy policy, VerifiedToken verified, int ttlSeconds) {
        try (ExchangeRateLimiter.Place place = limiter.enter(policy.id(), verified.jtiHash())
                .orElseThrow(CiOidcExchangeService::rejected)) {
            Instant issuedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            Instant jtiExpiry = verified.expiresAt().plus(OidcJwtVerifier.CLOCK_SKEW).truncatedTo(ChronoUnit.MICROS);
            Instant expiresAt = issuedAt.plusSeconds(ttlSeconds);
            String rawToken = CiExchangeToken.PREFIX + randomUrlSecret();
            Commit commit = steps.commitExchange(policy, randomExchangeId(), Sha256.ofText(rawToken).hex(), verified,
                    jtiExpiry, issuedAt, expiresAt);
            return switch (commit) {
                case Commit.Issued(List<String> scopes) -> {
                    place.issued();
                    yield Optional.of(new ExchangeResult(rawToken, expiresAt, ttlSeconds, policy.projectId(), policy.id(),
                            scopes));
                }
                case Commit.PolicyChanged() -> Optional.empty();
                // a used token is refused outright: the next policy would exchange it a second time
                case Commit.TokenUsed() -> throw rejected();
            };
        }
    }

    /**
     * Authenticates a presented {@code vdc_} exchange token against the database and verifies both the exchange row
     * and its parent OIDC trust policy remain active.
     */
    public Optional<CiCaller> authenticate(@Nullable String rawToken) {
        if (rawToken == null || !rawToken.startsWith(CiExchangeToken.PREFIX) || rawToken.length() < 20) {
            return Optional.empty();
        }
        String hash = Sha256.ofText(rawToken).hex();
        return steps.authenticate(hash, clock.instant());
    }

    /** How many policies have a tracked limit now. */
    int trackedPolicies() {
        return limiter.trackedPolicies();
    }

    private static int clampTtl(@Nullable Integer requested) {
        if (requested == null) {
            return DEFAULT_TTL_SECONDS;
        }
        if (requested < MIN_TTL_SECONDS) {
            return MIN_TTL_SECONDS;
        }
        return Math.min(requested, MAX_TTL_SECONDS);
    }

    private String randomExchangeId() {
        byte[] bytes = new byte[8];
        random.nextBytes(bytes);
        return "cx_" + HexFormat.of().formatHex(bytes);
    }

    private String randomUrlSecret() {
        byte[] bytes = new byte[TOKEN_RANDOM_BYTES];
        random.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }

    private static TrustException rejected() {
        return new TrustException(TrustCode.CI_OIDC_REJECTED, List.of());
    }
}
