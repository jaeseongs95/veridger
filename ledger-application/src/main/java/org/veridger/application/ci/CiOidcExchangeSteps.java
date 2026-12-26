// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.ci;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.application.ci.OidcJwtVerifier.VerifiedToken;
import org.veridger.database.repository.CiExchangeTokenRepository;
import org.veridger.database.repository.OidcJtiRepository;
import org.veridger.database.repository.OidcTrustRepository;
import org.veridger.domain.model.CiExchangeToken;
import org.veridger.domain.model.OidcTrustPolicy;
import org.veridger.domain.rule.OidcTrustState;
import org.veridger.domain.rule.Scope;

/**
 * Short-transaction database steps for {@link CiOidcExchangeService} so remote OIDC discovery/JWKS HTTP I/O
 * executes strictly outside any database transaction.
 */
@Service
@Transactional
@RequiredArgsConstructor
class CiOidcExchangeSteps {

    /** What became of an exchange when it was stored. */
    sealed interface Commit {

        /** The exchange token is stored and the token is used up; the scopes follow the current state of the policy. */
        record Issued(List<String> scopes) implements Commit {
        }

        /** The policy was paused, revoked or removed since it verified the token; the token is not used up. */
        record PolicyInactive() implements Commit {
        }

        /** The token was exchanged before. */
        record TokenUsed() implements Commit {
        }
    }

    private final OidcTrustService trustService;
    private final OidcTrustRepository trusts;
    private final OidcJtiRepository jtis;
    private final CiExchangeTokenRepository exchanges;

    @Transactional(readOnly = true)
    List<OidcTrustPolicy> activePolicies(String projectId, String issuer) {
        return trustService.listActiveByProjectAndIssuer(projectId, issuer);
    }

    /**
     * Holds {@code policyId} while it is {@link OidcTrustState#ACTIVE}, consumes {@code jtiHash} to prevent replay, and persists
     * the short-lived {@code vdc_} exchange token. A change of the policy waits for the hold, so it revokes this token with the
     * others; behind a change the token follows the policy as it is now.
     */
    Commit commitExchange(String policyId, String projectId, String exchangeId, String tokenHash,
            VerifiedToken verified, Instant jtiExpiry, Instant issuedAt, Instant expiresAt) {
        if (!trusts.holdActive(policyId)) {
            return new Commit.PolicyInactive();
        }
        OidcTrustRepository.PolicyRow livePolicy = trusts.findById(policyId).orElseThrow();
        if (!jtis.consume(policyId, verified.jtiHash(), jtiExpiry, issuedAt)) {
            return new Commit.TokenUsed();
        }
        boolean allowsSync = livePolicy.allowSyncFlag() == 1;
        String allowedScopes = allowsSync
                ? CiExchangeToken.UPLOAD_AND_SYNC
                : CiExchangeToken.UPLOAD_ONLY;
        CiExchangeToken stored = new CiExchangeToken(exchangeId, policyId, projectId, tokenHash,
                allowedScopes, verified.subject(), verified.ciRef(), verified.ciCommit(), issuedAt, expiresAt, null);
        exchanges.insert(stored);
        List<String> scopes = allowsSync
                ? List.of(Scope.TEST_UPLOAD.token(), Scope.TEST_SYNC.token())
                : List.of(Scope.TEST_UPLOAD.token());
        return new Commit.Issued(scopes);
    }

    @Transactional(readOnly = true)
    Optional<CiCaller> authenticate(String tokenHash, Instant now) {
        Optional<CiExchangeToken> found = exchanges.findByTokenHash(tokenHash);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        CiExchangeToken token = found.orElseThrow();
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
}
