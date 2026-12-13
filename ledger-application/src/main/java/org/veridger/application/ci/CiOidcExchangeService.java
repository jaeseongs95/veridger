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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.ci.OidcJwtVerifier.ParsedJwt;
import org.veridger.application.ci.OidcJwtVerifier.VerifiedToken;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.OidcJtiRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.value.ProjectId;
import org.veridger.domain.value.Sha256;

/**
 * Exchanges verified vendor-neutral OIDC JWTs for short-lived database-verified CI credentials ({@code vdc_}).
 * Enforces a per-policy 60-calls-per-minute rate limit (never IP-based), {@code jti} replay prevention, and a
 * 15-minute default / 1-hour maximum lifetime.
 */
@Service
@Transactional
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

    private final OidcTrustService trustService;
    private final OidcTrustRepository trusts;
    private final OidcJwtVerifier verifier;
    private final OidcJtiRepository jtis;
    private final CiExchangeTokenRepository exchanges;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Deque<Instant>> rateWindows = new ConcurrentHashMap<>();

    public CiOidcExchangeService(OidcTrustService trustService, OidcTrustRepository trusts, OidcJwtVerifier verifier,
            OidcJtiRepository jtis, CiExchangeTokenRepository exchanges, Clock clock) {
        this.trustService = trustService;
        this.trusts = trusts;
        this.verifier = verifier;
        this.jtis = jtis;
        this.exchanges = exchanges;
        this.clock = clock;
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
        List<OidcTrustPolicy> candidates = trustService.listActiveByProjectAndIssuer(normalizedProject, issuer);
        if (candidates.isEmpty()) {
            throw rejected();
        }
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        for (OidcTrustPolicy policy : candidates) {
            checkRateLimit(policy.id(), now);
            Optional<VerifiedToken> verifiedOpt = verifier.verifyAgainst(parsed, policy);
            if (verifiedOpt.isEmpty()) {
                continue;
            }
            VerifiedToken verified = verifiedOpt.orElseThrow();
            Instant jtiExpiry = verified.expiresAt().plus(OidcJwtVerifier.CLOCK_SKEW).truncatedTo(ChronoUnit.MICROS);
            if (!jtis.consume(policy.id(), verified.jtiHash(), jtiExpiry, now)) {
                throw rejected();
            }
            int ttlSeconds = clampTtl(requestedTtlSeconds);
            Instant expiresAt = now.plusSeconds(ttlSeconds);
            String exchangeId = randomExchangeId();
            String rawToken = CiExchangeToken.PREFIX + randomUrlSecret();
            String tokenHash = Sha256.ofText(rawToken).hex();
            String allowedScopes = policy.allowsSync()
                    ? CiExchangeToken.UPLOAD_AND_SYNC
                    : CiExchangeToken.UPLOAD_ONLY;
            CiExchangeToken stored = new CiExchangeToken(exchangeId, policy.id(), normalizedProject, tokenHash,
                    allowedScopes, verified.subject(), verified.ciRef(), verified.ciCommit(), now, expiresAt, null);
            exchanges.insert(stored);
            List<String> scopes = policy.allowsSync()
                    ? List.of("test_upload", "test_sync")
                    : List.of("test_upload");
            return new ExchangeResult(rawToken, expiresAt, ttlSeconds, normalizedProject, policy.id(), scopes);
        }
        throw rejected();
    }

    /**
     * Authenticates a presented {@code vdc_} exchange token against the database and verifies both the exchange row
     * and its parent OIDC trust policy remain active.
     */
    @Transactional(readOnly = true)
    public Optional<CiCaller> authenticate(String rawToken) {
        if (rawToken == null || !rawToken.startsWith(CiExchangeToken.PREFIX) || rawToken.length() < 20) {
            return Optional.empty();
        }
        String hash = Sha256.ofText(rawToken).hex();
        Optional<CiExchangeToken> found = exchanges.findByTokenHash(hash);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        CiExchangeToken token = found.orElseThrow();
        Instant now = clock.instant();
        if (!token.isLive(now)) {
            return Optional.empty();
        }
        Optional<OidcTrustRepository.PolicyRow> policy = trusts.findById(token.trustId());
        if (policy.isEmpty() || policy.orElseThrow().state() != OidcTrustState.ACTIVE) {
            return Optional.empty();
        }
        boolean allowSync = token.allowsSync() && policy.orElseThrow().allowSyncFlag() == 1;
        return Optional.of(new CiCaller(token.authorId(), token.id(), token.projectId(), null, allowSync,
                token.ciSubject(), token.ciRef(), token.ciCommit(), true));
    }

    private void checkRateLimit(String policyId, Instant now) {
        if (rateWindows.size() >= MAX_TRACKED_POLICIES && !rateWindows.containsKey(policyId)) {
            rateWindows.clear();
        }
        Deque<Instant> timestamps = rateWindows.computeIfAbsent(policyId, ignored -> new ArrayDeque<>());
        Instant cutoff = now.minus(RATE_WINDOW);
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
