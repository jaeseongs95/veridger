// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthClientRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OAuthTokenRepository.PruneResult;

/**
 * Short single-batch retention cleanup transaction for expired OAuth authorization codes and token families, and then for
 * the dynamically registered clients that were registered before the cutoff and that no code or family refers to any
 * more (a client that was never used, or whose last family expired or was revoked before the cutoff). Manually
 * registered clients are kept.
 */
@Service
@Transactional
public class OAuthPruneService {

    public static final Duration MIN_RETENTION = Duration.ofMinutes(15);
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

    public OAuthPruneService(OAuthAuthCodeRepository authCodes, OAuthTokenRepository tokens,
            OAuthClientRepository clients) {
        this.authCodes = authCodes;
        this.tokens = tokens;
        this.clients = clients;
    }

    public BatchPruneResult pruneBatch(Instant cutoff, int batchSize) {
        int codes = authCodes.pruneExpired(cutoff, batchSize);
        PruneResult tokenPruned = tokens.pruneExpiredAndRevoked(cutoff, batchSize);
        int deletedClients = clients.deleteUnusedDynamic(cutoff, batchSize);
        return new BatchPruneResult(codes, tokenPruned.deletedFamilies(), tokenPruned.deletedTokens(), deletedClients);
    }
}
