// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.CiTokenRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.domain.error.TrustCode;
import org.veridger.domain.error.TrustException;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.CiToken;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;
import org.veridger.domain.value.AuthorId;

/**
 * Unified CI Bearer authentication and database liveness verification for {@code vdu_} upload tokens and {@code vdc_}
 * OIDC exchange tokens. Called on every HTTP request, every upload chunk, and every publish/sync commit.
 */
@Service
@Transactional
@RequiredArgsConstructor
public class CiAuthService {

    private final CiTokenService tokenService;
    private final CiOidcExchangeService exchangeService;
    private final CiTokenRepository ciTokens;
    private final CiExchangeTokenRepository ciExchanges;
    private final OidcTrustRepository oidcTrusts;
    private final Clock clock;

    /** Returns true when {@code rawToken} carries one of the CI credential prefixes ({@code vdu_} or {@code vdc_}). */
    public static boolean looksLikeCiToken(@Nullable String rawToken) {
        return rawToken != null
                && (rawToken.startsWith(CiToken.PREFIX) || rawToken.startsWith(CiExchangeToken.PREFIX));
    }

    /** Authenticates a Bearer token from {@code /api/ci/**} against the database. */
    public Optional<CiCaller> authenticateBearer(@Nullable String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rawToken.strip();
        if (trimmed.startsWith(CiToken.PREFIX)) {
            return tokenService.authenticate(trimmed);
        }
        if (trimmed.startsWith(CiExchangeToken.PREFIX)) {
            return exchangeService.authenticate(trimmed);
        }
        return Optional.empty();
    }

    /** {@link #authorizeWrite(AuthorId, String, String, String, Scope)} for a caller of this request. */
    public void authorizeWrite(CiCaller caller, String projectId, Scope requiredScope) {
        authorizeWrite(caller.authorId(), caller.credentialId(), projectId, caller.milestoneId(), requiredScope);
    }

    /**
     * {@link #requireLive} for a write, called in every transaction that writes for a CI caller: the row that a revocation changes
     * (the upload token, the trust policy of an exchange token) is written first, so a revocation at the same moment waits until
     * the write has ended, and a write behind a revocation is refused.
     */
    public void authorizeWrite(AuthorId author, @Nullable String credentialId, String projectId,
            @Nullable String milestoneId, Scope requiredScope) {
        String credential = author.session();
        boolean live = author.value().startsWith(AuthorId.CI_OIDC_PREFIX) ? oidcTrusts.holdActive(credential)
                : ciTokens.touchLastUsed(credential, clock.instant());
        if (!live) {
            throw new TrustException(TrustCode.CI_CREDENTIAL_INVALID, List.of());
        }
        requireLive(author, credentialId, projectId, milestoneId, requiredScope);
    }

    /**
     * Re-verifies in the database that a CI caller's underlying upload token or OIDC exchange credential + trust
     * policy is still live and authorizes {@code requiredScope} on {@code projectId} (and {@code milestoneId} if
     * non-null).
     */
    @Transactional(readOnly = true)
    public void requireLive(AuthorId author, @Nullable String credentialId, String projectId,
            @Nullable String milestoneId, Scope requiredScope) {
        Instant now = clock.instant();
        String value = author.value();
        if (value.startsWith(AuthorId.CI_PREFIX)) {
            String tokenId = author.session();
            CiToken token = ciTokens.findById(tokenId)
                    .filter(t -> t.isLive(now))
                    .orElseThrow(() -> new TrustException(TrustCode.CI_CREDENTIAL_INVALID, List.of()));
            if (!Objects.equals(token.projectId(), projectId) || requiredScope != Scope.TEST_UPLOAD) {
                throw new TrustException(TrustCode.CI_SCOPE_FORBIDDEN,
                        List.of(requiredScope.token(), projectId));
            }
            if (token.milestoneId() != null && milestoneId != null
                    && !Objects.equals(token.milestoneId(), milestoneId)) {
                throw new TrustException(TrustCode.CI_SCOPE_FORBIDDEN,
                        List.of(requiredScope.token(), milestoneId));
            }
            return;
        }
        if (value.startsWith(AuthorId.CI_OIDC_PREFIX)) {
            String trustId = author.session();
            OidcTrustRepository.PolicyRow policy = oidcTrusts.findById(trustId)
                    .filter(p -> p.state() == OidcTrustState.ACTIVE)
                    .orElseThrow(() -> new TrustException(TrustCode.CI_CREDENTIAL_INVALID, List.of()));
            if (!Objects.equals(policy.projectId(), projectId)) {
                throw new TrustException(TrustCode.CI_SCOPE_FORBIDDEN,
                        List.of(requiredScope.token(), projectId));
            }
            boolean allowSync = policy.allowSyncFlag() == 1;
            if (credentialId != null && !credentialId.isBlank()) {
                CiExchangeToken exchange = ciExchanges.findById(credentialId)
                        .filter(ex -> Objects.equals(ex.trustId(), trustId) && ex.isLive(now))
                        .orElseThrow(() -> new TrustException(TrustCode.CI_CREDENTIAL_INVALID, List.of()));
                allowSync = allowSync && exchange.allowsSync();
            }
            if (requiredScope == Scope.TEST_SYNC && !allowSync) {
                throw new TrustException(TrustCode.CI_SCOPE_FORBIDDEN,
                        List.of(requiredScope.token(), projectId));
            }
            if (requiredScope != Scope.TEST_UPLOAD && requiredScope != Scope.TEST_SYNC) {
                throw new TrustException(TrustCode.CI_SCOPE_FORBIDDEN,
                        List.of(requiredScope.token(), projectId));
            }
            return;
        }
        throw new TrustException(TrustCode.CI_CREDENTIAL_INVALID, List.of());
    }
}
