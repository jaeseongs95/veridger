// SPDX-License-Identifier: AGPL-3.0-or-later

package org.veridger.mcp.ci;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.veridger.application.ci.CiPruneService;
import org.veridger.application.ci.CiPruneService.PruneCounts;

/** Periodically removes expired OIDC {@code jti} replay entries and expired/revoked CI exchange credentials. */
@Component
public class CiPruneSchedule {

    private static final Logger LOG = LoggerFactory.getLogger(CiPruneSchedule.class);

    private final CiPruneService prune;

    public CiPruneSchedule(CiPruneService prune) {
        this.prune = prune;
    }

    @Scheduled(fixedDelay = 900_000L, initialDelay = 120_000L)
    public void pruneExpired() {
        PruneCounts counts = prune.pruneBatch(CiPruneService.DEFAULT_BATCH_SIZE);
        if (counts.deletedJtis() > 0 || counts.deletedExchanges() > 0) {
            LOG.info("pruned expired CI rows: jtis={} exchanges={}", counts.deletedJtis(), counts.deletedExchanges());
        }
    }
}
