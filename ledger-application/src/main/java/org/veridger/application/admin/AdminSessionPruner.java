// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.application.admin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * One run of the pruning of the admin session records: the families (and their tokens) that expired or were revoked longer
 * ago than the retention. The run calls {@link AdminSessionService#pruneBatch} once per batch, so every batch is a short
 * transaction of its own: its row locks end at its commit, a sign-in or a token rotation waits for one batch at most, and a
 * failure of a later batch leaves the batches before it committed (the failure itself is thrown, and the next run starts
 * again from what is left).
 *
 * <p>The run ends: the cutoff ({@code now - retention}) is taken once, at its start, and no family becomes prunable for that
 * cutoff while the run goes on (a new family expires after now, a revocation is stamped now, both after the cutoff), so every
 * full batch takes rows from a set that only shrinks. The run stops at the first batch that is not full, and in any case after
 * {@code maxBatches} batches; what is left then waits for the next run.
 */
@Component
public class AdminSessionPruner {

    /**
     * What one run did.
     *
     * @param deletedFamilies the session families deleted by all its batches
     * @param deletedTokens the tokens deleted with them
     * @param batches how many batches (transactions) it ran
     * @param capped whether it stopped at the batch limit with its last batch full (more rows may be left for the next run)
     */
    public record Run(int deletedFamilies, int deletedTokens, int batches, boolean capped) {
    }

    private final AdminSessionService sessions;
    private final Clock clock;

    public AdminSessionPruner(AdminSessionService sessions, Clock clock) {
        this.sessions = sessions;
        this.clock = clock;
    }

    /** A run with the batch size and the batch limit of the product. */
    public Run prune(@Nullable Duration retention) {
        return prune(retention, AdminSessionService.PRUNE_BATCH_SIZE, AdminSessionService.PRUNE_MAX_BATCHES);
    }

    /**
     * A run of at most {@code maxBatches} batches of at most {@code batchSize} families each.
     *
     * @throws IllegalArgumentException when the retention is missing or shorter than {@link AdminSessionService#MIN_RETENTION},
     *     or a bound is below 1
     */
    public Run prune(@Nullable Duration retention, int batchSize, int maxBatches) {
        if (retention == null || retention.compareTo(AdminSessionService.MIN_RETENTION) < 0) {
            throw new IllegalArgumentException("retention must be at least " + AdminSessionService.MIN_RETENTION);
        }
        if (batchSize < 1 || maxBatches < 1) {
            throw new IllegalArgumentException("batchSize and maxBatches must be at least 1");
        }
        Instant cutoff = clock.instant().minus(retention);
        int families = 0;
        int tokens = 0;
        for (int batch = 1; batch <= maxBatches; batch++) {
            AdminSessionService.PrunedBatch pruned = sessions.pruneBatch(cutoff, batchSize);
            families += pruned.deletedFamilies();
            tokens += pruned.deletedTokens();
            if (pruned.deletedFamilies() < batchSize) {
                return new Run(families, tokens, batch, false);
            }
        }
        return new Run(families, tokens, maxBatches, true);
    }
}
