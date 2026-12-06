// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.veridger.database.repository.OAuthAuthCodeRepository;
import org.veridger.database.repository.OAuthTokenRepository;
import org.veridger.database.repository.OAuthTokenRepository.PruneResult;

/** Short single-batch retention cleanup transaction for expired OAuth authorization codes and token families. */
@Service
@Transactional
public class OAuthPruneService {

    public static final Duration MIN_RETENTION = Duration.ofMinutes(15);
    public static final int PRUNE_BATCH_SIZE = 200;
    public static final int PRUNE_MAX_BATCHES = 10;

    public record BatchPruneResult(int deletedCodes, int deletedFamilies, int deletedRefreshTokens) {
    }

    private final OAuthAuthCodeRepository authCodes;
    private final OAuthTokenRepository tokens;

    public OAuthPruneService(OAuthAuthCodeRepository authCodes, OAuthTokenRepository tokens) {
        this.authCodes = authCodes;
        this.tokens = tokens;
    }

    public BatchPruneResult pruneBatch(Instant cutoff, int batchSize) {
        int codes = authCodes.pruneExpired(cutoff, batchSize);
        PruneResult tokenPruned = tokens.pruneExpiredAndRevoked(cutoff, batchSize);
        return new BatchPruneResult(codes, tokenPruned.deletedFamilies(), tokenPruned.deletedTokens());
    }
}
