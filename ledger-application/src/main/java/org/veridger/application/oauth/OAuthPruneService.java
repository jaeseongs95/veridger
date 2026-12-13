// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthPendingConsentRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OAuthTokenRepository.PruneResult;
import org.veridger.domain.model.OAuthTokenFamily;

/**
 * Short retention cleanup transactions of one batch: {@link #pruneCodesAndFamilies} for expired OAuth authorization codes
 * and token families, and then {@link #pruneUnusedClients} for the dynamically registered clients that were registered
 * before the cutoff and that no code or family refers to any more (a client that was never used, or whose last family
 * expired or was revoked before the cutoff). Manually registered clients are kept.
 *
 * <p>The two are separate transactions, so the cleanup never holds a family row while it waits for a client row: the
 * clients are locked in a transaction that holds no family, as the owner's revocation of a client and a code exchange
 * lock the client row before its families.
 */
@Service
@Transactional
public class OAuthPruneService {

    public static final Duration MIN_RETENTION = Duration.ofMinutes(15);
    /** Unused dynamically registered clients are pruned after 24 hours regardless of longer general retention. */
    public static final Duration UNUSED_DCR_RETENTION = Duration.ofHours(24);
    public static final int PRUNE_BATCH_SIZE = 200;
    public static final int PRUNE_MAX_BATCHES = 10;

    public record BatchPruneResult(int deletedCodes, int deletedFamilies, int deletedRefreshTokens,
            int deletedClients) {

        /** Whether a kind of row filled the batch, so more of it may be left for another batch. */
        public boolean full(int batchSize) {
            return deletedCodes >= batchSize || deletedFamilies >= batchSize || deletedClients >= batchSize;
        }
    }

    private final OAuthAuthCodeRepository authCodes;
    private final OAuthTokenRepository tokens;
    private final OAuthClientRepository clients;
    private final OAuthPendingConsentRepository pendingConsents;
    private final Clock clock;

    public OAuthPruneService(OAuthAuthCodeRepository authCodes, OAuthTokenRepository tokens,
            OAuthClientRepository clients) {
        this(authCodes, tokens, clients, null, null);
    }

    @Autowired
    public OAuthPruneService(OAuthAuthCodeRepository authCodes, OAuthTokenRepository tokens,
            OAuthClientRepository clients, OAuthPendingConsentRepository pendingConsents, Clock clock) {
        this.authCodes = authCodes;
        this.tokens = tokens;
        this.clients = clients;
        this.pendingConsents = pendingConsents;
        this.clock = clock;
    }

    /** One batch of expired codes, expired/consumed pending consents, and expired/revoked token families; no client is deleted. */
    public BatchPruneResult pruneCodesAndFamilies(Instant cutoff, int batchSize) {
        if (pendingConsents != null) {
            Instant consentCutoff = clock == null ? cutoff : clock.instant();
            pendingConsents.pruneExpiredOrConsumed(consentCutoff, batchSize);
        }
        int codes = authCodes.pruneExpired(cutoff, batchSize);
        PruneResult tokenPruned = tokens.pruneExpiredAndRevoked(cutoff, batchSize);
        return new BatchPruneResult(codes, tokenPruned.deletedFamilies(), tokenPruned.deletedTokens(), 0);
    }

    /** One batch of unused dynamically registered clients, in a transaction of its own; the number deleted. */
    public int pruneUnusedClients(Instant cutoff, int batchSize) {
        return clients.deleteUnusedDynamic(cutoff, batchSize);
    }

    /**
     * Stores the end of up to {@code batchSize} live connections that hold no unused refresh token as their expiry: such a
     * connection can authenticate only until the last access token issued for it expires
     * ({@link OAuthTokenFamily#endsAt}), so every reader of the expiry (the connection lists of the admin web and the CLI
     * among them) sees it end then. An expiry is only brought forward, the rows in {@link OAuthTokenRepository#FAMILY_LOCK_ORDER},
     * and the number of connections whose expiry moved is answered.
     */
    public int endConnectionsWithoutRefreshToken(Instant now, Duration accessTokenTtl, int batchSize) {
        int ended = 0;
        List<OAuthTokenFamily> families = tokens.findLiveFamiliesWithoutRefreshToken(now, batchSize).stream()
                .sorted(Comparator.comparing(OAuthTokenFamily::familyId, OAuthTokenRepository.FAMILY_LOCK_ORDER))
                .toList();
        for (OAuthTokenFamily family : families) {
            Instant end = family.endsAt(false, accessTokenTtl);
            if (end.isBefore(family.expiresAt())) {
                tokens.capFamilyExpiry(family.familyId(), end);
                ended++;
            }
        }
        return ended;
    }
}
