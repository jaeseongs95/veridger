// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.veridger.application.ci.OidcJwtVerifier.ParsedJwt;
import org.veridger.application.ci.OidcJwtVerifier.VerifiedToken;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;

/**
 * Exchanges verified vendor-neutral OIDC JWTs for short-lived database-verified CI credentials ({@code vdc_}).
 * Enforces a per-policy limit of 60 verified exchanges per minute (never IP-based; a token that no policy verifies is not\n * counted), {@code jti} replay prevention, and a
 * 15-minute default / 1-hour maximum lifetime.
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
    private static final Duration RATE_WINDOW = Duration.ofMinutes(1);
    private static final int MAX_TRACKED_POLICIES = 1024;
    private static final int TOKEN_RANDOM_BYTES = 32;
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    /** Exchange response containing the one-time short-lived {@code vdc_} token and granted CI scopes. */
    public record ExchangeResult(String accessToken, Instant expiresAt, int expiresInSeconds, String projectId,
            String trustId, List<String> scopes) {
    }

    private final CiOidcExchangeSteps steps;
    private final OidcJwtVerifier verifier;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Deque<Instant>> rateWindows = new ConcurrentHashMap<>();

    public CiOidcExchangeService(CiOidcExchangeSteps steps, OidcJwtVerifier verifier, Clock clock) {
        this.steps = steps;
        this.verifier = verifier;
        this.clock = clock;
    }

    /** Returns an exchange service sharing the same transactional database steps and clock with {@code customVerifier}. */
    public CiOidcExchangeService withVerifier(OidcJwtVerifier customVerifier) {
        return new CiOidcExchangeService(steps, customVerifier, clock);
    }

    /**
     * Verifies {@code rawOidcJwt} against active OIDC trust policies of {@code projectId}, consumes its {@code jti}
     * digest, and issues a short-lived {@code vdc_} credential persisted in {@code test_ci_exchange}.
     */
    public ExchangeResult exchange(String projectId, String rawOidcJwt, Integer requestedTtlSeconds) {
        if (projectId == null || projectId.isBlank()) {
            throw rejected();
        }
        String normalizedProject = ProjectId.of(projectId.strip()).value();
        Optional<ParsedJwt> parsedOpt = verifier.parseStructure(rawOidcJwt);
        if (parsedOpt.isEmpty()) {
            throw rejected();
        }
        ParsedJwt parsed = parsedOpt.orElseThrow();
        String issuer = parsed.issuer();
        if (issuer == null || issuer.isBlank()) {
            throw rejected();
        }
        List<OidcTrustPolicy> candidates = steps.activePolicies(normalizedProject, issuer);
        if (candidates.isEmpty()) {
            throw rejected();
        }
        Instant checkAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        for (OidcTrustPolicy policy : candidates) {
            Optional<VerifiedToken> verifiedOpt = verifier.verifyAgainst(parsed, policy);
            if (verifiedOpt.isEmpty()) {
                continue;
            }
            // counted only once the policy verified the token: a forged token cannot use up the limit of the policy
            checkRateLimit(policy.id(), checkAt);
            VerifiedToken verified = verifiedOpt.orElseThrow();
            Instant issuedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            Instant jtiExpiry = verified.expiresAt().plus(OidcJwtVerifier.CLOCK_SKEW).truncatedTo(ChronoUnit.MICROS);
            int ttlSeconds = clampTtl(requestedTtlSeconds);
            Instant expiresAt = issuedAt.plusSeconds(ttlSeconds);
            String exchangeId = randomExchangeId();
            String rawToken = CiExchangeToken.PREFIX + randomUrlSecret();
            String tokenHash = Sha256.ofText(rawToken).hex();
            Optional<List<String>> scopesOpt = steps.commitExchange(policy.id(), normalizedProject, exchangeId,
                    tokenHash, verified, jtiExpiry, issuedAt, expiresAt);
            if (scopesOpt.isEmpty()) {
                throw rejected();
            }
            return new ExchangeResult(rawToken, expiresAt, ttlSeconds, normalizedProject, policy.id(),
                    scopesOpt.orElseThrow());
        }
        throw rejected();
    }

    /**
     * Authenticates a presented {@code vdc_} exchange token against the database and verifies both the exchange row
     * and its parent OIDC trust policy remain active.
     */
    public Optional<CiCaller> authenticate(String rawToken) {
        if (rawToken == null || !rawToken.startsWith(CiExchangeToken.PREFIX) || rawToken.length() < 20) {
            return Optional.empty();
        }
        String hash = Sha256.ofText(rawToken).hex();
        return steps.authenticate(hash, clock.instant());
    }

    private void checkRateLimit(String policyId, Instant now) {
        Instant cutoff = now.minus(RATE_WINDOW);
        if (rateWindows.size() >= MAX_TRACKED_POLICIES && !rateWindows.containsKey(policyId)) {
            forgetIdleWindows(cutoff);
        }
        Deque<Instant> timestamps = rateWindows.computeIfAbsent(policyId, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && !timestamps.peekFirst().isAfter(cutoff)) {
                timestamps.removeFirst();
            }
            if (timestamps.size() >= RATE_LIMIT_PER_MINUTE) {
                throw new TrustException(TrustCode.CI_OIDC_RATE_LIMITED, List.of());
            }
            timestamps.addLast(now);
        }
    }

    /**
     * Drops the windows of the policies without an exchange in the last minute. Only verified exchanges are tracked, so the windows
     * that stay belong to policies that are in use and are never reset.
     */
    private void forgetIdleWindows(Instant cutoff) {
        rateWindows.entrySet().removeIf(entry -> {
            Deque<Instant> timestamps = entry.getValue();
            synchronized (timestamps) {
                Instant last = timestamps.peekLast();
                return last == null || !last.isAfter(cutoff);
            }
        });
    }

    private static int clampTtl(Integer requested) {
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
