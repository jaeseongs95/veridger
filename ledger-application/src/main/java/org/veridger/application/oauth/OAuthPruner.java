// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.oauth;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.veridger.application.oauth.OAuthPruneService.BatchPruneResult;

/**
 * Bounded multi-batch retention runner for expired OAuth codes, revoked/expired token families and unused dynamically
 * registered clients.
 */
@Component
public class OAuthPruner {

    public record Run(int deletedCodes, int deletedFamilies, int deletedRefreshTokens, int deletedClients, int batches,
            boolean capped) {
    }

    private final OAuthPruneService pruneService;
    private final Clock clock;

    public OAuthPruner(OAuthPruneService pruneService, Clock clock) {
        this.pruneService = pruneService;
        this.clock = clock;
    }

    /**
     * Ends the live connections without an unused refresh token whose last access token has expired, by storing that
     * end as their expiry (see {@link OAuthPruneService#endConnectionsWithoutRefreshToken}); one batch of
     * {@link OAuthPruneService#PRUNE_BATCH_SIZE}, the latest expiry first, per call.
     */
    public int endConnectionsWithoutRefreshToken(@Nullable Duration accessTokenTtl) {
        if (accessTokenTtl == null || accessTokenTtl.isNegative() || accessTokenTtl.isZero()) {
            throw new IllegalArgumentException("accessTokenTtl must be positive");
        }
        return pruneService.endConnectionsWithoutRefreshToken(clock.instant(), accessTokenTtl,
                OAuthPruneService.PRUNE_BATCH_SIZE);
    }

    public Run prune(@Nullable Duration retention) {
        return prune(retention, OAuthPruneService.PRUNE_BATCH_SIZE, OAuthPruneService.PRUNE_MAX_BATCHES);
    }

    public Run prune(@Nullable Duration retention, int batchSize, int maxBatches) {
        if (retention == null || retention.compareTo(OAuthPruneService.MIN_RETENTION) < 0) {
            throw new IllegalArgumentException("retention must be at least " + OAuthPruneService.MIN_RETENTION);
        }
        if (batchSize < 1 || maxBatches < 1) {
            throw new IllegalArgumentException("batchSize and maxBatches must be at least 1");
        }
        Instant now = clock.instant();
        Instant cutoff = now.minus(retention);
        Duration unusedDcrRetention = retention.compareTo(OAuthPruneService.UNUSED_DCR_RETENTION) < 0
                ? retention
                : OAuthPruneService.UNUSED_DCR_RETENTION;
        Instant unusedDcrCutoff = now.minus(unusedDcrRetention);
        int codes = 0;
        int families = 0;
        int refreshTokens = 0;
        int clients = 0;
        for (int batch = 1; batch <= maxBatches; batch++) {
            // two transactions: the clients are deleted after the codes, pending consents, and families of the batch committed
            BatchPruneResult tokens = pruneService.pruneCodesAndFamilies(cutoff, batchSize);
            BatchPruneResult step = new BatchPruneResult(tokens.deletedCodes(), tokens.deletedFamilies(),
                    tokens.deletedRefreshTokens(), pruneService.pruneUnusedClients(unusedDcrCutoff, batchSize));
            codes += step.deletedCodes();
            families += step.deletedFamilies();
            refreshTokens += step.deletedRefreshTokens();
            clients += step.deletedClients();
            if (!step.full(batchSize)) {
                return new Run(codes, families, refreshTokens, clients, batch, false);
            }
        }
        return new Run(codes, families, refreshTokens, clients, maxBatches, true);
    }
}
